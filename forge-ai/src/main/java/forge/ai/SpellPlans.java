package forge.ai;

import forge.game.ability.ApiType;
import forge.game.card.Card;
import forge.game.card.CardCollection;
import forge.game.card.CardLists;
import forge.game.card.CardUtil;
import forge.game.keyword.Keyword;
import forge.game.phase.PhaseHandler;
import forge.game.phase.PhaseType;
import forge.game.player.Player;
import forge.game.spellability.Spell;
import forge.game.spellability.SpellAbility;
import forge.game.spellability.SpellAbilityStackInstance;
import forge.game.zone.ZoneType;

import java.util.List;
import java.util.function.Predicate;

import static forge.ai.TaughtCards.no;
import static forge.ai.TaughtCards.ownMain;
import static forge.ai.TaughtCards.yes;

/**
 * Spells whose first part does nothing by itself: it chooses, names, votes, shuffles or only takes a target, and what the
 * spell is for comes after it. The AI judged that first part. For some it said no, always; for others yes, always, and so
 * cast Tragic Arrogance with six creatures of its own against one, and Whirlwind Denial with nothing to counter.
 * Like in {@link TaughtCards}, null means "no opinion", and nothing here may draw from the RNG.
 */
public final class SpellPlans {
    private SpellPlans() {
    }

    static AiAbilityDecision spell(final Player ai, final SpellAbility sa) {
        if (sa.getApi() == ApiType.RepeatEach && sa.hasParam("RepeatSpellAbilities")) {
            return answerStack(ai, sa);
        }
        if (copiesOwnCreature(sa)) {
            return copyOwnCreature(ai, sa);
        }
        if (revealsForLife(sa)) {
            return ai.getLife() >= LIFE_TO_REVEAL && quiet(ai) && (ownMain(ai) || endOfTheirTurn(ai)) ? yes() : no(AiPlayDecision.AnotherTime);
        }
        final Integer gain = sweepGain(ai, sa);
        if (gain != null) {
            return !ownMain(ai) || !quiet(ai) ? no(AiPlayDecision.AnotherTime)
                    : gain >= TaughtCards.WORTH_A_SWEEP ? yes() : no(AiPlayDecision.CantPlayAi);
        }
        switch (sa.getHostCard().getName()) {
        case "Day of Black Sun":
            return dayOfBlackSun(ai, sa);
        case "Abundant Harvest":
        case "Unexpected Results":
            return ownMain(ai) && quiet(ai) ? yes() : no(AiPlayDecision.AnotherTime);
        case "Expropriate":
            return ai.getGame().getPhaseHandler().is(PhaseType.MAIN2, ai) && quiet(ai) ? yes() : no(AiPlayDecision.WaitForMain2);
        case "Throes of Chaos":
            return throesOfChaos(ai, sa);
        case "Echocasting Symposium":
            return echocastingSymposium(ai, sa);
        case "Finale of Promise":
            return finaleOfPromise(ai, sa);
        case "Twisted Fealty":
            return twistedFealty(ai, sa);
        case "Assault on Osgiliath":
            return assaultOnOsgiliath(ai, sa);
        case "Insurrection":
            return insurrection(ai);
        case "Sylvan Awakening":
            return sylvanAwakening(ai, sa);
        case "Blue Sun's Twilight":
            return blueSunsTwilight(ai, sa);
        case "Mirrorform":
            return mirrorform(ai, sa);
        default:
            return null;
        }
    }

    private static boolean quiet(final Player ai) {
        return ai.getGame().getStack().isEmpty();
    }

    private static boolean endOfTheirTurn(final Player ai) {
        final PhaseHandler ph = ai.getGame().getPhaseHandler();
        return ph.is(PhaseType.END_OF_TURN) && ai.equals(ph.getNextTurn());
    }

    private static int value(final Card c) {
        return c.isCreature() ? ComputerUtilCard.evaluateCreature(c) : c.isToken() ? 40 : c.isLand() ? 100 : 60 + 30 * c.getCMC();
    }

    // -- sweeps ------------------------------------------------------------------------------

    /** What the opponents lose to it more than the AI does, or null when it is not one of them. */
    private static Integer sweepGain(final Player ai, final SpellAbility sa) {
        final Predicate<Card> nonland = c -> !c.isLand();
        final Predicate<Card> dies = c -> c.canBeDestroyed();
        switch (sa.getHostCard().getName()) {
        case "Tragic Arrogance":
            return keepingOneOfEach(ai, nonland, true);
        case "Mythos of Snapdax":
            return keepingOneOfEach(ai, nonland, false);
        case "Winnowing":
            return winnowing(ai);
        case "Single Combat":
            return lost(ai, c -> c.isCreature() || c.isPlaneswalker(), 1, 1);
        case "Consuming Tide":
            return lost(ai, nonland, 1, 1) / 2;
        case "Depopulate":
            return lost(ai, dies.and(Card::isCreature), 0, 0);
        case "Devastating Mastery":
            return lost(ai, dies.and(nonland), 0, sa.getPayCosts().getTotalMana().getCMC() <= 4 ? 2 : 0);
        case "Solar Blaze":
            return lost(ai, dies.and(c -> c.isCreature() && c.getNetPower() > 0
                    && ComputerUtilCombat.getEnoughDamageToKill(c, c.getNetPower(), c, false) <= c.getNetPower()), 0, 0);
        default:
            return null;
        }
    }

    /** Everyone loses what {@code hit} says but for the best few of it. */
    private static int lost(final Player ai, final Predicate<Card> hit, final int iKeep, final int theyKeep) {
        int gain = 0;
        for (final Player p : ai.getGame().getPlayers()) {
            final boolean mine = p.equals(ai);
            final CardCollection gone = CardLists.filter(p.getCardsIn(ZoneType.Battlefield), hit);
            gone.sort((a, b) -> Integer.compare(value(b), value(a)));
            for (final Card c : gone.subList(Math.min(gone.size(), mine ? iKeep : theyKeep), gone.size())) {
                gain += mine ? -value(c) : value(c);
            }
        }
        return gain;
    }

    /** Each player keeps an artifact, a creature, an enchantment and a planeswalker. */
    private static int keepingOneOfEach(final Player ai, final Predicate<Card> hit, final boolean iChoose) {
        int gain = 0;
        for (final Player p : ai.getGame().getPlayers()) {
            final boolean mine = p.equals(ai);
            final CardCollection gone = CardLists.filter(p.getCardsIn(ZoneType.Battlefield), hit);
            final CardCollection kept = new CardCollection();
            for (final Predicate<Card> kind : List.<Predicate<Card>>of(Card::isArtifact, Card::isCreature, Card::isEnchantment, Card::isPlaneswalker)) {
                final CardCollection some = CardLists.filter(gone, kind);
                some.sort((a, b) -> Integer.compare(value(b), value(a)));
                if (!some.isEmpty()) {
                    kept.add(mine || !iChoose ? some.getFirst() : some.getLast());
                }
            }
            gone.removeAll(kept);
            for (final Card c : gone) {
                gain += mine ? -value(c) : value(c);
            }
        }
        return gain;
    }

    /** The AI chooses a creature for each player, and those that share a type with it stay. */
    private static int winnowing(final Player ai) {
        int gain = 0;
        for (final Player p : ai.getGame().getPlayers()) {
            final boolean mine = p.equals(ai);
            final CardCollection own = p.getCreaturesInPlay();
            if (own.isEmpty()) {
                continue;
            }
            final Card kept = mine ? ComputerUtilCard.getBestCreatureAI(own) : ComputerUtilCard.getWorstCreatureAI(own);
            for (final Card c : own) {
                if (c != kept && !c.sharesCreatureTypeWith(kept)) {
                    gain += mine ? -value(c) : value(c);
                }
            }
        }
        return gain;
    }

    /** Tragic Arrogance, Winnowing: what an opponent may keep is the AI's choice, and the best was the wrong one. */
    public static Card keptByAnOpponent(final Player ai, final SpellAbility sa, final Iterable<Card> options) {
        if (!AiController.fixesCastVetoes(ai) || !"Remembered".equals(sa.getParam("ControlledByPlayer"))) {
            return null;
        }
        final String name = sa.getHostCard().getName();
        if (!name.equals("Tragic Arrogance") && !name.equals("Winnowing")) {
            return null;
        }
        Card worst = null;
        for (final Card c : options) {
            if (!c.getController().isOpponentOf(ai)) {
                return null;
            }
            if (worst == null || value(c) < value(worst)) {
                worst = c;
            }
        }
        return worst;
    }

    /** All creatures with mana value X or less lose their abilities and are destroyed: the X that gains the most. */
    private static AiAbilityDecision dayOfBlackSun(final Player ai, final SpellAbility sa) {
        if (!ownMain(ai) || !quiet(ai)) {
            return no(AiPlayDecision.AnotherTime);
        }
        final int most = ComputerUtilCost.setMaxXValue(sa, ai, false);
        int best = -1;
        int bestGain = 0;
        for (int x = 0; x <= most; x++) {
            final int limit = x;
            final int gain = lost(ai, c -> c.isCreature() && c.getCMC() <= limit, 0, 0);
            if (gain > bestGain) {
                best = x;
                bestGain = gain;
            }
        }
        if (best < 0 || bestGain < TaughtCards.WORTH_A_SWEEP) {
            return no(AiPlayDecision.CantPlayAi);
        }
        sa.setXManaCostPaid(best);
        return yes();
    }

    // -- the stack ---------------------------------------------------------------------------

    /** Whirlwind Denial: counter everything of an opponent on the stack unless they pay {4} for each. */
    private static AiAbilityDecision answerStack(final Player ai, final SpellAbility sa) {
        int worth = 0;
        int things = 0;
        int theirMana = 0;
        for (final SpellAbilityStackInstance si : ai.getGame().getStack()) {
            final Player who = si.getActivatingPlayer();
            if (who == null || !who.isOpponentOf(ai)) {
                continue;
            }
            things++;
            worth += si.isSpell() && si.getSourceCard() != null ? Math.max(1, si.getSourceCard().getCMC()) : 1;
            theirMana = Math.max(theirMana, ComputerUtilMana.getAvailableManaEstimate(who));
        }
        if (things == 0) {
            return no(AiPlayDecision.AnotherTime);
        }
        return worth >= 3 && (theirMana < 4 * things || worth >= 6) ? yes() : no(AiPlayDecision.CantPlayAi);
    }

    private static boolean copiesOwnCreature(final SpellAbility sa) {
        return sa.getApi() == ApiType.CopySpellAbility && sa.usesTargeting() && "Spell".equals(sa.getParam("TargetType"))
                && sa.getParamOrDefault("ValidTgts", "").equals("Creature.YouCtrl");
    }

    /** Double Major: copy the creature it is casting. */
    private static AiAbilityDecision copyOwnCreature(final Player ai, final SpellAbility sa) {
        final SpellAbility top = ai.getGame().getStack().peekAbility();
        if (top == null || !top.isSpell() || !ai.equals(top.getActivatingPlayer()) || !top.getHostCard().isCreature()) {
            return no(AiPlayDecision.AnotherTime);
        }
        if (top.getHostCard().getCMC() < 3 || !top.canBeTargetedBy(sa)) {
            return no(AiPlayDecision.CantPlayAi);
        }
        sa.resetTargets();
        sa.getTargets().add(top);
        return yes();
    }

    // -- life for cards ----------------------------------------------------------------------

    private static final int LIFE_TO_REVEAL = 12;

    /** Ad Nauseam: put the top card into your hand, lose its mana value in life, as often as you like. */
    public static boolean revealsForLife(final SpellAbility sa) {
        final SpellAbility again = sa.getApi() == ApiType.Repeat && sa.hasParam("RepeatOptional") ? sa.getAdditionalAbility("RepeatSubAbility") : null;
        return again != null && again.getApi() == ApiType.Dig && "Hand".equals(again.getParam("DestinationZone"))
                && again.getSubAbility() != null && again.getSubAbility().getApi() == ApiType.LoseLife;
    }

    /** Once more, as long as no card there is can bring it in danger, and it can still hold what it draws. */
    public static boolean revealAgain(final Player ai) {
        final int most = ai.getGame().getPhaseHandler().isPlayerTurn(ai) ? 9 : 8;
        return ai.getLife() >= LIFE_TO_REVEAL && ai.getCardsIn(ZoneType.Hand).size() < most && ai.getCardsIn(ZoneType.Library).size() > 10;
    }

    // -- one card each -----------------------------------------------------------------------

    /** Abundant Harvest: a land while it is short of them, a spell after that. Null when that is not the choice. */
    public static SpellAbility landOrSpell(final Player ai, final List<SpellAbility> modes) {
        SpellAbility land = null;
        SpellAbility spell = null;
        for (final SpellAbility mode : modes) {
            if (mode.getApi() == ApiType.DigUntil && "Card.Land".equals(mode.getParam("Valid"))) {
                land = mode;
            } else if (mode.getApi() == ApiType.DigUntil && "Card.nonLand".equals(mode.getParam("Valid"))) {
                spell = mode;
            }
        }
        if (land == null || spell == null || !AiController.fixesCastVetoes(ai)) {
            return null;
        }
        final int inHand = CardLists.count(ai.getCardsIn(ZoneType.Hand), Card::isLand);
        final int lands = ai.getLandsInPlay().size() + inHand;
        return lands < 4 || (lands < 6 && inHand == 0) ? land : spell;
    }

    /** Cascade from the hand; again from the graveyard only for a land it does not need any more. */
    private static AiAbilityDecision throesOfChaos(final Player ai, final SpellAbility sa) {
        if (!ownMain(ai) || !quiet(ai)) {
            return no(AiPlayDecision.AnotherTime);
        }
        final boolean again = sa.getHostCard().isInZone(ZoneType.Graveyard);
        return !again || ai.getLandsInPlay().size() >= 6 ? yes() : no(AiPlayDecision.CostNotAcceptable);
    }

    /** Target player creates a token that is a copy of a creature you control: the AI itself, and its best that is not legendary. */
    private static AiAbilityDecision echocastingSymposium(final Player ai, final SpellAbility sa) {
        final SpellAbility copy = sa.getSubAbility();
        if (!ownMain(ai) || !quiet(ai) || copy == null) {
            return no(AiPlayDecision.AnotherTime);
        }
        sa.resetTargets();
        copy.resetTargets();
        if (!sa.canTarget(ai)) {
            return no(AiPlayDecision.TargetingFailed);
        }
        sa.getTargets().add(ai);
        final Card best = ComputerUtilCard.getBestCreatureAI(CardLists.filter(CardUtil.getValidCardsToTarget(copy),
                c -> c.getController().equals(ai) && !c.getType().isLegendary()));
        if (best == null || value(best) < 150) {
            return no(AiPlayDecision.TargetingFailed);
        }
        copy.getTargets().add(best);
        return yes();
    }

    /** Casts an instant and a sorcery with mana value X or less from the graveyard: the largest of each that it would cast now. */
    private static AiAbilityDecision finaleOfPromise(final Player ai, final SpellAbility sa) {
        final SpellAbility second = sa.getSubAbility();
        if (!ownMain(ai) || !quiet(ai) || second == null) {
            return no(AiPlayDecision.AnotherTime);
        }
        final int most = ComputerUtilCost.setMaxXValue(sa, ai, false);
        sa.resetTargets();
        second.resetTargets();
        final Card instant = castableAgain(ai, sa, Card::isInstant, most);
        final Card sorcery = castableAgain(ai, sa, Card::isSorcery, most);
        final int x = Math.max(instant == null ? 0 : instant.getCMC(), sorcery == null ? 0 : sorcery.getCMC());
        if (x < 1 || (instant == null ? 0 : instant.getCMC()) + (sorcery == null ? 0 : sorcery.getCMC()) < 2) {
            return no(AiPlayDecision.MissingNeededCards);
        }
        sa.setXManaCostPaid(most >= 10 ? most : x);
        if (instant != null) {
            sa.getTargets().add(instant);
        }
        if (sorcery != null) {
            second.getTargets().add(sorcery);
        }
        return yes();
    }

    private static Card castableAgain(final Player ai, final SpellAbility sa, final Predicate<Card> kind, final int most) {
        final CardCollection options = CardLists.filter(ai.getCardsIn(ZoneType.Graveyard), kind.and(c -> c.getCMC() <= most && c.getCMC() > 0
                && c != sa.getHostCard()));
        CardLists.sortByCmcDesc(options);
        final AiController brains = ((PlayerControllerAi) ai.getController()).getAi();
        for (final Card c : options) {
            for (final SpellAbility spell : ComputerUtilAbility.getSpellAbilities(new CardCollection(c), ai)) {
                if (!(spell instanceof Spell) || spell.getApi() == ApiType.Counter || spell.getHostCard().getName().equals(sa.getHostCard().getName())) {
                    continue;
                }
                final Spell test = (Spell) spell.copy();
                test.setActivatingPlayer(ai);
                if (brains.canPlayFromEffectAI(test, false, true) == AiPlayDecision.WillPlay) {
                    return c;
                }
            }
        }
        return null;
    }

    // -- attacks -----------------------------------------------------------------------------

    private static boolean beforeAttack(final Player ai) {
        return ai.getGame().getPhaseHandler().is(PhaseType.MAIN1, ai) && quiet(ai);
    }

    /** Take a creature for the turn and attack with it; the Role goes on the AI's own best creature, which stays. */
    private static AiAbilityDecision twistedFealty(final Player ai, final SpellAbility sa) {
        final SpellAbility role = sa.getSubAbility();
        if (!beforeAttack(ai) || role == null) {
            return no(AiPlayDecision.AnotherTime);
        }
        sa.resetTargets();
        role.resetTargets();
        final Card taken = ComputerUtilCard.getBestCreatureAI(CardLists.filter(CardUtil.getValidCardsToTarget(sa),
                c -> c.getController().isOpponentOf(ai) && c.getNetPower() >= 3 && !c.hasKeyword(Keyword.DEFENDER)));
        if (taken == null) {
            return no(AiPlayDecision.TargetingFailed);
        }
        sa.getTargets().add(taken);
        final Card own = ComputerUtilCard.getBestCreatureAI(CardLists.filter(CardUtil.getValidCardsToTarget(role), c -> c.getController().equals(ai)));
        role.getTargets().add(own == null ? taken : own);
        return yes();
    }

    /** An Army of X that has haste and double strike this turn. */
    private static AiAbilityDecision assaultOnOsgiliath(final Player ai, final SpellAbility sa) {
        if (!beforeAttack(ai)) {
            return no(AiPlayDecision.AnotherTime);
        }
        final int most = ComputerUtilCost.setMaxXValue(sa, ai, false);
        final int others = CardLists.count(ai.getCreaturesInPlay(), c -> c.getType().hasCreatureType("Goblin") || c.getType().hasCreatureType("Orc"));
        if (most + others < 3 || most < 1) {
            return no(AiPlayDecision.CantAffordX);
        }
        sa.setXManaCostPaid(most);
        return yes();
    }

    /** All creatures, for one attack. */
    private static AiAbilityDecision insurrection(final Player ai) {
        if (!beforeAttack(ai)) {
            return no(AiPlayDecision.AnotherTime);
        }
        int taken = 0;
        for (final Card c : ai.getOpponents().getCreaturesInPlay()) {
            taken += c.hasKeyword(Keyword.DEFENDER) ? 0 : Math.max(0, c.getNetPower());
        }
        return taken >= 5 ? yes() : no(AiPlayDecision.CantPlayAi);
    }

    /** The lands that are still untapped attack as 2/2s that nothing destroys. */
    private static AiAbilityDecision sylvanAwakening(final Player ai, final SpellAbility sa) {
        if (!beforeAttack(ai)) {
            return no(AiPlayDecision.AnotherTime);
        }
        final int lands = CardLists.count(ai.getLandsInPlay(), c -> !c.isTapped()) - sa.getPayCosts().getTotalMana().getCMC();
        int through = 0;
        for (final Player p : ai.getOpponents()) {
            final int blockers = CardLists.count(p.getCreaturesInPlay(), c -> !c.isTapped());
            through = Math.max(through, 2 * (lands - blockers) >= p.getLife() ? 100 : 2 * (lands - blockers));
        }
        return through >= 6 ? yes() : no(AiPlayDecision.CantPlayAi);
    }

    // -- control and copies ------------------------------------------------------------------

    /** Gain control of a creature with mana value X or less, and a copy of it for X of 5 or more. */
    private static AiAbilityDecision blueSunsTwilight(final Player ai, final SpellAbility sa) {
        if (!ownMain(ai) || !quiet(ai)) {
            return no(AiPlayDecision.AnotherTime);
        }
        final int most = ComputerUtilCost.setMaxXValue(sa, ai, false);
        sa.setXManaCostPaid(most);
        sa.resetTargets();
        final Card best = ComputerUtilCard.getBestCreatureAI(CardLists.filter(CardUtil.getValidCardsToTarget(sa),
                c -> c.getController().isOpponentOf(ai) && c.getCMC() <= most));
        if (best == null || value(best) < 150) {
            return no(AiPlayDecision.TargetingFailed);
        }
        sa.setXManaCostPaid(most >= 5 ? most : best.getCMC());
        sa.getTargets().add(best);
        return yes();
    }

    /** All its nonland permanents become copies of the best creature there is, before they attack. */
    private static AiAbilityDecision mirrorform(final Player ai, final SpellAbility sa) {
        if (!beforeAttack(ai)) {
            return no(AiPlayDecision.AnotherTime);
        }
        sa.resetTargets();
        final Card best = ComputerUtilCard.getBestCreatureAI(CardLists.filter(CardUtil.getValidCardsToTarget(sa), c -> c.isCreature() && !c.getType().isLegendary()));
        if (best == null) {
            return no(AiPlayDecision.TargetingFailed);
        }
        int gain = 0;
        for (final Card c : ai.getCardsIn(ZoneType.Battlefield)) {
            gain += c.isLand() ? 0 : value(best) - value(c);
        }
        if (gain < 300) {
            return no(AiPlayDecision.CantPlayAi);
        }
        sa.getTargets().add(best);
        return yes();
    }
}
