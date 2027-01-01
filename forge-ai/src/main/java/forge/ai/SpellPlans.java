package forge.ai;

import java.util.stream.Collectors;
import java.util.Comparator;
import java.util.Arrays;
import forge.game.ability.AbilityUtils;
import forge.game.combat.Combat;
import java.util.function.ToIntFunction;
import java.util.ArrayList;
import forge.game.card.CardCollectionView;
import forge.card.CardType;
import forge.game.ability.ApiType;
import forge.game.card.Card;
import forge.game.card.CardCollection;
import forge.game.card.CardLists;
import forge.game.card.CardUtil;
import forge.game.keyword.Keyword;
import forge.game.phase.PhaseHandler;
import forge.game.phase.PhaseType;
import forge.game.player.Player;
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
        if (sa.getApi() == ApiType.GenericChoice && landOrSpell(ai, sa.getAdditionalAbilityList("Choices")) != null) {
            return quiet(ai) && (sa.getHostCard().isInstant() && !ai.getGame().getPhaseHandler().isPlayerTurn(ai) ? endOfTheirTurn(ai) : ownMain(ai))
                    ? yes() : no(AiPlayDecision.AnotherTime);
        }
        if (sa.getApi() == ApiType.Proliferate && sa.getSubAbility() != null && sa.getSubAbility().getApi() == ApiType.Draw) {
            return ai.getGame().getPhaseHandler().is(PhaseType.MAIN2, ai) && quiet(ai) ? yes() : no(AiPlayDecision.WaitForMain2);
        }
        if (sa.getApi() == ApiType.TargetOnly && sa.getSubAbility() != null && sa.getSubAbility().getApi() == ApiType.EachDamage
                && "Targeted".equals(sa.getSubAbility().getParam("Defined")) && sa.getSubAbility().getParamOrDefault("DefinedDamagers", "").startsWith("Valid ")) {
            return allStrikeOne(ai, sa);
        }
        if (returnsByX(sa)) {
            return returnByX(ai, sa);
        }
        if (isFreeCard(ai, sa)) {
            return ownMain(ai) && quiet(ai) ? yes() : no(AiPlayDecision.AnotherTime);
        }
        final Integer gain = sweepGain(ai, sa);
        if (gain != null) {
            return !ownMain(ai) || !quiet(ai) ? no(AiPlayDecision.AnotherTime)
                    : gain >= TaughtCards.WORTH_A_SWEEP ? yes() : no(AiPlayDecision.CantPlayAi);
        }
        switch (sa.getHostCard().getName()) {
        case "Day of Black Sun":
            return dayOfBlackSun(ai, sa);
        case "Moonmist":
            return SpellApiToAi.Converter.get(ApiType.Fog).canPlay(ai, sa);
        case "Victimize":
            return victimize(ai, sa);
        case "Highway Robbery":
            return highwayRobbery(ai);
        case "Smell Fear":
            return smellFear(ai, sa);
        case "Spinning Wheel Kick":
            return spinningWheelKick(ai, sa);
        case "Friendly Rivalry":
            return friendlyRivalry(ai, sa);
        case "How to Start a Riot":
            return howToStartARiot(ai, sa);
        case "Random Encounter":
            return randomEncounter(ai);
        case "Commandeer":
            return commandeer(ai, sa);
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
        case "Entrancing Melody":
            return entrancingMelody(ai, sa);
        case "Snowborn Simulacra":
            return perTarget(ai, sa, c -> !c.isLand(), SpellPlans::worthCopying, 2);
        case "Mass Manipulation":
            return perTarget(ai, sa, c -> c.getController().isOpponentOf(ai), SpellPlans::value, 1);
        case "Doppelgang":
            return perTarget(ai, sa, c -> !c.getType().isLegendary() || !c.getController().equals(ai), SpellPlans::worthCopying, 1);
        case "March of Swirling Mist":
            return marchOfSwirlingMist(ai, sa);
        case "Mirrorform":
            return mirrorform(ai, sa);
        default:
            return null;
        }
    }

    /** "X target ..." with X = 0: Hide on the Ceiling was cast like that in 182 of 334 cases, Snowborn Simulacra in all 203. */
    static AiAbilityDecision notForNothing(final Player ai, final SpellAbility sa, final AiAbilityDecision decision) {
        if (!decision.willingToPlay() || !sa.isSpell() || !sa.usesTargeting() || !AiController.fixesCastVetoes(ai)
                || sa.getTargetRestrictions() == null || !"X".equals(sa.getTargetRestrictions().getMaxTargets())
                || !"Count$xPaid".equals(sa.getSVar("X"))) {
            return decision;
        }
        for (SpellAbility part = sa; part != null; part = part.getSubAbility()) {
            if (part.usesTargeting() && !part.getTargets().isEmpty()) {
                return decision;
            }
        }
        return no(AiPlayDecision.TargetingFailed);
    }

    /** Ornate Imitations, Giant Secrets, Open the Way: a spell with X in its cost for which nobody had said how much X is, so none. */
    static boolean leavesItsXOpen(final SpellAbility sa) {
        final Integer x = sa.getRootAbility().getXManaCostPaid();
        return (x == null || x <= 0) && sa.isSpell() && sa.getApi() != ApiType.PermanentCreature
                && sa.getApi() != ApiType.PermanentNoncreature && sa.costHasManaX() && "Count$xPaid".equals(sa.getSVar("X"))
                && !(sa.usesTargeting() && Arrays.stream(sa.getTargetRestrictions().getValidTgts()).anyMatch(t -> t.contains("X")));
    }

    /** Moonmist's hint asks for a Human that can transform, but the card also prevents the combat damage. */
    static boolean isMoreThanItsHint(final Card card) {
        return card.getName().equals("Moonmist");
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
        case "Blasphemous Edict":
            return lost(ai, c -> c.isCreature() && c.canBeSacrificedBy(sa, true), 0, 0);
        case "Ultima":
            return ai.getGame().getPhaseHandler().is(PhaseType.MAIN2) ? lost(ai, c -> (c.isCreature() || c.isArtifact()) && c.canBeDestroyed(), 0, 0) : 0;
        case "Tragic Arrogance":
            return keepingOneOfEach(ai, nonland, true);
        case "Mythos of Snapdax":
            return keepingOneOfEach(ai, nonland, false);
        case "Winnowing":
            return winnowing(ai);
        case "Extinction Event":
            return Math.max(byParity(ai, true), byParity(ai, false));
        case "Mutinous Massacre": // and the creatures that are left attack for the AI
            return Math.max(byParity(ai, true), byParity(ai, false)) + 80;
        case "Widespread Brutality":
            return widespreadBrutality(ai);
        case "No Witnesses":
            return lost(ai, dies.and(Card::isCreature), 0, 0);
        case "Consumed by History":
            return lost(ai, c -> c.isCreature() && c.canBeDestroyed() && ComputerUtilCombat.getEnoughDamageToKill(c, 3, c, false) <= 3, 0, 0);
        case "Stick Together":
            return keepingAParty(ai);
        case "Slaughter the Strong":
        case "Destined Confrontation":
            return keepingPower(ai, 4);
        case "The Great Aurora":
            return 100 + lost(ai, nonland, 0, 0); // everyone draws as many as they shuffled in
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

    private static int byParity(final Player ai, final boolean odd) {
        return lost(ai, c -> c.isCreature() && (c.getCMC() % 2 == 1) == odd, 0, 0);
    }

    /** Extinction Event: exile every creature with an odd or an even mana value. */
    public static boolean choosesParityOfCreatures(final SpellAbility sa) {
        return sa.getHostCard() != null && (sa.getHostCard().getName().equals("Extinction Event") || sa.getHostCard().getName().equals("Mutinous Massacre"));
    }

    public static boolean oddHitsMore(final Player ai) {
        return byParity(ai, true) > byParity(ai, false);
    }

    /** Two counters on an Army, which then deals its power to every creature that is none; the Army is worth a card itself. */
    private static int widespreadBrutality(final Player ai) {
        final int power = 2 + ai.getCreaturesInPlay().stream().filter(c -> c.getType().hasCreatureType("Army"))
                .mapToInt(Card::getNetPower).max().orElse(0);
        return 120 + lost(ai, c -> c.isCreature() && !c.getType().hasCreatureType("Army") && c.canBeDestroyed()
                && ComputerUtilCombat.getEnoughDamageToKill(c, power, c, false) <= power, 0, 0);
    }

    /** Each player keeps a Cleric, a Rogue, a Warrior and a Wizard at most. */
    private static int keepingAParty(final Player ai) {
        int gain = 0;
        for (final Player p : ai.getGame().getPlayers()) {
            final CardCollection gone = new CardCollection(p.getCreaturesInPlay());
            gone.sort((a, b) -> Integer.compare(value(b), value(a)));
            for (final String type : CardType.Constant.PARTY_TYPES) {
                gone.stream().filter(c -> c.getType().hasCreatureType(type)).findFirst().ifPresent(gone::remove);
            }
            final int lost = gone.stream().mapToInt(SpellPlans::value).sum();
            gain += p.equals(ai) ? -lost : lost;
        }
        return gain;
    }

    /** Each player keeps creatures with a total power of {@code most}: the best selection of them. */
    private static int keepingPower(final Player ai, final int most) {
        int gain = 0;
        for (final Player p : ai.getGame().getPlayers()) {
            final int[] kept = new int[most + 1];
            int all = 0;
            for (final Card c : p.getCreaturesInPlay()) {
                final int power = Math.max(0, c.getNetPower());
                all += value(c);
                for (int i = most; i >= power; i--) {
                    kept[i] = Math.max(kept[i], kept[i - power] + value(c));
                }
            }
            gain += p.equals(ai) ? kept[most] - all : all - kept[most];
        }
        return gain;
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
        final SpellAbility top = quiet(ai) ? null : ai.getGame().getStack().peekAbility();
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
    public static SpellAbility landOrSpell(final Player ai, final List<? extends SpellAbility> modes) {
        SpellAbility land = null;
        SpellAbility spell = null;
        for (final SpellAbility mode : modes) {
            final String what = mode.getApi() == ApiType.DigUntil ? mode.getParam("Valid") : mode.getApi() == ApiType.Seek ? mode.getParam("Type") : "";
            if ("Card.Land".equals(what)) {
                land = mode;
            } else if ("Card.nonLand".equals(what)) {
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

    /** Discard a card or sacrifice a land, and draw two. */
    /** "Choose two creature cards in your graveyard. Sacrifice a creature. If you do, return them": the worst for the best two. */
    private static AiAbilityDecision victimize(final Player ai, final SpellAbility sa) {
        if (!ai.getGame().getPhaseHandler().is(PhaseType.MAIN2, ai) || !quiet(ai)) {
            return no(AiPlayDecision.WaitForMain2);
        }
        final SpellAbility rise = sa.getSubAbility();
        final Card given = ComputerUtilCard.getWorstCreatureAI(ai.getCreaturesInPlay());
        rise.setActivatingPlayer(ai);
        rise.resetTargets();
        final List<Card> back = CardUtil.getValidCardsToTarget(rise).stream().sorted(Comparator.comparingInt((Card c) -> -ComputerUtilCard.evaluateCreature(c))
                .thenComparingInt(Card::getId)).limit(2).collect(Collectors.toList());
        if (given == null || back.size() < 2) {
            return no(AiPlayDecision.MissingNeededCards);
        }
        if (ComputerUtilCard.evaluateCreature(back.get(0)) + ComputerUtilCard.evaluateCreature(back.get(1)) < Trade.value(given) + 120) {
            return no(AiPlayDecision.CostNotAcceptable);
        }
        rise.getTargets().addAll(back);
        return yes();
    }

    private static AiAbilityDecision highwayRobbery(final Player ai) {
        if (!ownMain(ai) || !quiet(ai)) {
            return no(AiPlayDecision.AnotherTime);
        }
        return ai.getCardsIn(ZoneType.Hand).size() >= 2 || ai.getLandsInPlay().size() >= 6 ? yes() : no(AiPlayDecision.CostNotAcceptable);
    }

    /** Highway Robbery: the card that is discarded is a land or the worst in hand, so that comes first. Null when it is not that choice. */
    public static SpellAbility discardOrLand(final Player ai, final List<? extends SpellAbility> modes) {
        if (!AiController.fixesCastVetoes(ai) || modes.size() != 2 || modes.stream().anyMatch(m -> m.getApi() != ApiType.Draw || !m.hasParam("UnlessSwitched"))) {
            return null;
        }
        final SpellAbility discard = modes.stream().filter(m -> m.getParamOrDefault("UnlessCost", "").startsWith("Discard")).findFirst().orElse(null);
        final SpellAbility land = modes.stream().filter(m -> m.getParamOrDefault("UnlessCost", "").startsWith("Sac<1/Land")).findFirst().orElse(null);
        return discard == null || land == null ? null : ai.getCardsIn(ZoneType.Hand).isEmpty() ? land : discard;
    }

    // -- fights ------------------------------------------------------------------------------

    private static boolean kills(final Card source, final Card c) {
        return c.canBeDestroyed() && source.getNetPower() > 0 && (source.hasKeyword(Keyword.DEATHTOUCH) && !c.isPlaneswalker()
                || ComputerUtilCombat.getEnoughDamageToKill(c, source.getNetPower(), source, false) <= source.getNetPower());
    }

    /** Proliferate, and the fight that gains the most. */
    private static AiAbilityDecision smellFear(final Player ai, final SpellAbility sa) {
        final SpellAbility fighter = sa.getSubAbility();
        final SpellAbility fight = fighter == null ? null : fighter.getSubAbility();
        if (!ownMain(ai) || !quiet(ai) || fight == null) {
            return no(AiPlayDecision.AnotherTime);
        }
        fighter.resetTargets();
        fight.resetTargets();
        Card mine = null;
        Card theirs = null;
        int most = 60;
        for (final Card a : CardUtil.getValidCardsToTarget(fighter)) {
            for (final Card b : ai.getOpponents().getCreaturesInPlay()) {
                final int gain = (kills(a, b) ? value(b) : 0) - (kills(b, a) ? value(a) : 0);
                if (a.getController().equals(ai) && gain > most && b.canBeTargetedBy(fight)) {
                    mine = a;
                    theirs = b;
                    most = gain;
                }
            }
        }
        if (mine == null) {
            return no(AiPlayDecision.TargetingFailed);
        }
        fighter.getTargets().add(mine);
        fight.getTargets().add(theirs);
        return yes();
    }

    /** One or two of the AI's creatures, the second a legendary one, deal their power to an opponent's. */
    private static AiAbilityDecision friendlyRivalry(final Player ai, final SpellAbility sa) {
        final SpellAbility second = sa.getSubAbility();
        final SpellAbility damage = second == null ? null : second.getSubAbility();
        if (!quiet(ai) || !(ownMain(ai) || endOfTheirTurn(ai)) || damage == null) {
            return no(AiPlayDecision.AnotherTime);
        }
        sa.resetTargets();
        second.resetTargets();
        damage.resetTargets();
        final CardCollection first = CardLists.filter(CardUtil.getValidCardsToTarget(sa), c -> c.getController().equals(ai) && c.getNetPower() > 0);
        first.sort((a, b) -> Integer.compare(b.getNetPower(), a.getNetPower()));
        if (first.isEmpty()) {
            return no(AiPlayDecision.TargetingFailed);
        }
        final Card one = first.get(0);
        final Card two = first.stream().filter(c -> c != one && c.getType().isLegendary() && c.canBeTargetedBy(second)).findFirst().orElse(null);
        final int power = one.getNetPower() + (two == null ? 0 : two.getNetPower());
        final Card hit = ai.getOpponents().getCreaturesInPlay().stream().filter(c -> c.canBeTargetedBy(damage) && value(c) >= 120
                && (kills(one, c) || c.canBeDestroyed() && ComputerUtilCombat.getEnoughDamageToKill(c, power, one, false) <= power))
                .max((a, b) -> Integer.compare(value(a), value(b))).orElse(null);
        if (hit == null) {
            return no(AiPlayDecision.TargetingFailed);
        }
        sa.getTargets().add(one);
        if (two != null && !kills(one, hit)) {
            second.getTargets().add(two);
        }
        damage.getTargets().add(hit);
        return yes();
    }

    /** The creatures among four random cards attack once: before combat, in a deck with enough of them. */
    private static AiAbilityDecision randomEncounter(final Player ai) {
        final CardCollectionView library = ai.getCardsIn(ZoneType.Library);
        final long creatures = library.stream().filter(Card::isCreature).count();
        return !ai.getGame().getPhaseHandler().is(PhaseType.MAIN1, ai) || !quiet(ai) ? no(AiPlayDecision.AnotherTime)
                : library.size() > 8 && creatures * 4 >= library.size() ? yes() : no(AiPlayDecision.CantPlayAi);
    }

    /** Gain control of a noncreature spell: one that stays in play, or that gives its player cards or tokens. */
    private static AiAbilityDecision commandeer(final Player ai, final SpellAbility sa) {
        final SpellAbility top = quiet(ai) ? null : ai.getGame().getStack().peekAbility();
        if (top == null || !top.isSpell() || !top.getActivatingPlayer().isOpponentOf(ai)) {
            return no(AiPlayDecision.AnotherTime);
        }
        sa.resetTargets();
        final Card spell = top.getHostCard();
        final boolean worthIt = spell.isPermanent() ? !spell.isAura()
                : top.getApi() == ApiType.Draw || top.getApi() == ApiType.Token || top.getApi() == ApiType.AddTurn;
        if (!worthIt || spell.getCMC() < 4 || !sa.canTargetSpellAbility(top)) {
            return no(AiPlayDecision.TargetingFailed);
        }
        sa.getTargets().add(top);
        return yes();
    }

    /** A creature deals its power to each of X creatures or planeswalkers: as many as it kills and the mana pays for. */
    private static AiAbilityDecision spinningWheelKick(final Player ai, final SpellAbility sa) {
        final SpellAbility damage = sa.getSubAbility();
        if (!ownMain(ai) || !quiet(ai) || damage == null) {
            return no(AiPlayDecision.AnotherTime);
        }
        final int most = ComputerUtilCost.setMaxXValue(sa, ai, false);
        sa.resetTargets();
        damage.resetTargets();
        final Card kicker = CardUtil.getValidCardsToTarget(sa).stream().filter(c -> c.getController().equals(ai))
                .max((a, b) -> Integer.compare(a.getNetPower(), b.getNetPower())).orElse(null);
        if (most < 1 || kicker == null) {
            return no(AiPlayDecision.CantAffordX);
        }
        sa.getTargets().add(kicker);
        final CardCollection hit = CardLists.filter(ai.getOpponents().getCardsIn(ZoneType.Battlefield),
                c -> (c.isCreature() || c.isPlaneswalker()) && c.canBeTargetedBy(damage) && kills(kicker, c));
        hit.sort((a, b) -> Integer.compare(value(b), value(a)));
        final List<Card> chosen = hit.subList(0, Math.min(hit.size(), most));
        if (chosen.stream().mapToInt(SpellPlans::value).sum() < 120) {
            return no(AiPlayDecision.TargetingFailed);
        }
        sa.setXManaCostPaid(chosen.size());
        damage.getTargets().addAll(chosen);
        return yes();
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
        sa.setXManaCostPaid(most);
        final Card instant = castableAgain(ai, sa, Card::isInstant, most);
        final Card sorcery = castableAgain(ai, second, Card::isSorcery, most);
        final int x = Math.max(instant == null ? 0 : instant.getCMC(), sorcery == null ? 0 : sorcery.getCMC());
        if (x < 1 || (instant == null ? 0 : instant.getCMC()) + (sorcery == null ? 0 : sorcery.getCMC()) < 2) {
            return no(AiPlayDecision.MissingNeededCards);
        }
        sa.setXManaCostPaid(most >= 10 ? most : x);
        return yes();
    }

    /** The largest of them that it would cast now for nothing, which becomes the target of {@code part}. */
    static Card castableAgain(final Player ai, final SpellAbility part, final Predicate<Card> kind, final int most) {
        final CardCollection options = CardLists.filter(ai.getCardsIn(ZoneType.Graveyard), kind.and(c -> c.getCMC() <= most && c.getCMC() > 0
                && !c.getName().equals(part.getHostCard().getName())));
        CardLists.sortByCmcDesc(options);
        for (final Card c : options) {
            if (ComputerUtil.targetPlayableSpellCard(ai, List.of(c), part, true, false)) {
                return c;
            }
        }
        part.resetTargets();
        return null;
    }

    /** Thor, Rooting Moloch, Scholar of Combustion: "exile target card from your graveyard. You may play it until the end of your next turn." */
    static boolean aimReplay(final Player ai, final SpellAbility sa) {
        if (!sa.isTrigger() || sa.getApi() != ApiType.ChangeZone || !sa.usesTargeting() || !"Graveyard".equals(sa.getParam("Origin"))
                || !"Exile".equals(sa.getParam("Destination")) || !playsItLater(sa)) {
            return false;
        }
        final int lands = ai.getLandsInPlay().size();
        final int most = sa.findSubAbilityByType(ApiType.Play) != null ? Integer.MAX_VALUE : lands + 1;
        final CardCollection valid = CardLists.filter(CardUtil.getValidCardsToTarget(sa), c -> c.getOwner().equals(ai) && !c.isLand());
        Card chosen = castableAgain(ai, sa, c -> valid.contains(c), most);
        if (chosen == null) {
            chosen = valid.stream().filter(c -> c.getCMC() <= most).max(Comparator.comparingInt((Card c) -> c.getCMC()).thenComparingInt(c -> -c.getId())).orElse(null);
        }
        if (chosen == null) {
            return false;
        }
        sa.resetTargets();
        sa.getTargets().add(chosen);
        return true;
    }

    private static boolean playsItLater(final SpellAbility sa) {
        for (SpellAbility part = sa.getSubAbility(); part != null; part = part.getSubAbility()) {
            if (part.getApi() == ApiType.Play) {
                return true;
            }
            if (part.getApi() == ApiType.Effect && part.hasParam("StaticAbilities")) {
                for (final String name : part.getParam("StaticAbilities").split(",")) {
                    if (part.getSVar(name.trim()).contains("MayPlay$ True")) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    /** Agadeem's Awakening, Dance of the Manse, Postmortem Lunge: the largest X first, then what it brings back, then no more mana than that takes. */
    private static boolean returnsByX(final SpellAbility sa) {
        return sa.getApi() == ApiType.ChangeZone && sa.usesTargeting() && sa.costHasManaX() && "Graveyard".equals(sa.getParam("Origin"))
                && "Battlefield".equals(sa.getParam("Destination")) && sa.getParamOrDefault("ValidTgts", "").matches(".*cmc(LE|EQ)X.*") && "Count$xPaid".equals(sa.getSVar("X"));
    }

    private static AiAbilityDecision returnByX(final Player ai, final SpellAbility sa) {
        final boolean attacks = sa.getSubAbility() != null && sa.getSubAbility().getParamOrDefault("Keywords", "").contains("Haste");
        if (!quiet(ai) || !ai.getGame().getPhaseHandler().is(attacks ? PhaseType.MAIN1 : PhaseType.MAIN2, ai)) {
            return no(AiPlayDecision.AnotherTime);
        }
        final int most = ComputerUtilCost.setMaxXValue(sa, ai, false);
        final boolean exact = sa.getParam("ValidTgts").contains("cmcEQX");
        final boolean byNumber = "X".equals(sa.getParam("TargetMax"));
        int bestX = 0;
        int best = 0;
        for (int x = 1; x <= most; x++) {
            final int worth = aimByX(ai, sa, x);
            if (worth > best && (exact || byNumber || worth > best + 20)) {
                best = worth;
                bestX = x;
            }
        }
        // a creature for good is worth its card from about a 3/3 on; one that is exiled at the end of the turn has to hit hard
        if (bestX == 0 || best < (attacks ? 200 : 170)) {
            sa.resetTargets();
            return no(AiPlayDecision.MissingNeededCards);
        }
        aimByX(ai, sa, bestX);
        return yes();
    }

    private static int aimByX(final Player ai, final SpellAbility sa, final int x) {
        sa.setXManaCostPaid(x);
        sa.resetTargets();
        final CardCollection options = CardLists.filter(CardUtil.getValidCardsToTarget(sa), c -> c.getOwner().equals(ai) && !ComputerUtilCard.wouldDieToStaticPT(c));
        options.sort(Comparator.comparingInt((Card c) -> -value(c)).thenComparingInt(Card::getId));
        int worth = 0;
        for (final Card c : options) {
            if (sa.canAddMoreTarget() && sa.canTarget(c)) {
                sa.getTargets().add(c);
                worth += value(c);
            }
        }
        return worth;
    }

    /** Manamorphose: it gives back the mana that it costs and a card with it. */
    private static boolean isFreeCard(final Player ai, final SpellAbility sa) {
        return sa.getApi() == ApiType.Mana && sa.getSubAbility() != null && sa.getSubAbility().getApi() == ApiType.Draw && !sa.costHasManaX()
                && !sa.getSubAbility().usesTargeting() && sa.getPayCosts().getTotalMana() != null
                && AbilityUtils.calculateAmount(sa.getHostCard(), sa.getParamOrDefault("Amount", "1"), sa) * producedEach(sa) >= sa.getPayCosts().getTotalMana().getCMC();
    }

    private static int producedEach(final SpellAbility sa) {
        final String produced = sa.getParamOrDefault("Produced", "");
        return produced.startsWith("Combo") || produced.equals("Any") ? 1 : produced.split(" ").length;
    }

    /** How to Start a Riot: once the attackers are declared, menace for the best of them and +2/+0 for all. */
    private static AiAbilityDecision howToStartARiot(final Player ai, final SpellAbility sa) {
        final PhaseHandler ph = ai.getGame().getPhaseHandler();
        final SpellAbility all = sa.getSubAbility();
        if (!ph.is(PhaseType.COMBAT_DECLARE_ATTACKERS, ai) || !quiet(ai) || all == null || ph.getCombat() == null) {
            return no(AiPlayDecision.AnotherTime);
        }
        final CardCollection attackers = CardLists.filter(ph.getCombat().getAttackers(), c -> c.getController().equals(ai));
        final Player opp = ai.getWeakestOpponent();
        final int open = attackers.size() - CardLists.count(opp.getCreaturesInPlay(), c -> !c.isTapped());
        final int power = attackers.stream().mapToInt(c -> c.getNetPower() + 2).sum();
        if (attackers.size() < 3 && (power < opp.getLife() || open < 1)) {
            return no(AiPlayDecision.AnotherTime);
        }
        sa.resetTargets();
        all.resetTargets();
        final Card best = ComputerUtilCard.getBestCreatureAI(CardLists.filter(attackers, c -> sa.canTarget(c) && !c.hasKeyword(Keyword.MENACE)));
        if (best == null || !all.canTarget(ai)) {
            return no(AiPlayDecision.TargetingFailed);
        }
        sa.getTargets().add(best);
        all.getTargets().add(ai);
        return yes();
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
    /** Gain control of a creature with mana value X. It took tokens with X = 0, and nothing else. */
    private static AiAbilityDecision entrancingMelody(final Player ai, final SpellAbility sa) {
        if (!ownMain(ai) || !quiet(ai)) {
            return no(AiPlayDecision.AnotherTime);
        }
        sa.resetTargets();
        final int most = ComputerUtilCost.setMaxXValue(sa, ai, false);
        Card best = null;
        for (final Card c : ai.getOpponents().getCreaturesInPlay()) {
            sa.setXManaCostPaid(c.getCMC());
            if (c.getCMC() <= most && (best == null || value(c) > value(best)) && sa.canTarget(c)) {
                best = c;
            }
        }
        if (best == null || value(best) < 150) {
            return no(AiPlayDecision.TargetingFailed);
        }
        sa.setXManaCostPaid(best.getCMC());
        sa.getTargets().add(best);
        return yes();
    }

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

    /** What a copy of it is worth: an own legendary one would have to go at once. */
    private static int worthCopying(final Card c) {
        return c.isAura() || c.isEquipment() ? 30 : c.isLand() ? 60 : value(c);
    }

    /** "X target ...": as many as the mana pays for, the best ones first, and none that is worth little. */
    private static AiAbilityDecision perTarget(final Player ai, final SpellAbility sa, final Predicate<Card> which,
            final ToIntFunction<Card> worth, final int atLeast) {
        if (!ownMain(ai) || !quiet(ai)) {
            return no(AiPlayDecision.AnotherTime);
        }
        final int most = ComputerUtilCost.setMaxXValue(sa, ai, false);
        if (most < atLeast) {
            return no(AiPlayDecision.CantAffordX);
        }
        sa.setXManaCostPaid(most);
        sa.resetTargets();
        final CardCollection good = CardLists.filter(CardUtil.getValidCardsToTarget(sa), which.and(c -> worth.applyAsInt(c) >= 60));
        good.sort((a, b) -> Integer.compare(worth.applyAsInt(b), worth.applyAsInt(a)));
        final List<Card> chosen = new ArrayList<>(good.subList(0, Math.min(good.size(), most)));
        if (chosen.size() < atLeast || chosen.stream().mapToInt(worth).sum() < 120) {
            return no(AiPlayDecision.TargetingFailed);
        }
        sa.setXManaCostPaid(chosen.size());
        sa.getTargets().addAll(chosen);
        return yes();
    }

    /** The attackers phase out, when they are two or more or the life total is in danger. */
    private static AiAbilityDecision marchOfSwirlingMist(final Player ai, final SpellAbility sa) {
        final PhaseHandler ph = ai.getGame().getPhaseHandler();
        final Combat combat = ai.getGame().getCombat();
        if (combat == null || !quiet(ai) || !ph.getPlayerTurn().isOpponentOf(ai) || !ph.is(PhaseType.COMBAT_DECLARE_ATTACKERS)) {
            return no(AiPlayDecision.AnotherTime);
        }
        final int most = ComputerUtilCost.setMaxXValue(sa, ai, false);
        sa.setXManaCostPaid(most);
        sa.resetTargets();
        final CardCollection attackers = CardLists.filter(CardUtil.getValidCardsToTarget(sa), c -> combat.isAttacking(c) && c.getController().isOpponentOf(ai));
        attackers.sort((a, b) -> Integer.compare(b.getNetCombatDamage(), a.getNetCombatDamage()));
        final List<Card> chosen = new ArrayList<>(attackers.subList(0, Math.min(attackers.size(), most)));
        final int damage = chosen.stream().mapToInt(Card::getNetCombatDamage).sum();
        if (chosen.isEmpty() || damage < 6 && !ComputerUtilCombat.lifeInDanger(ai, combat)) {
            return no(AiPlayDecision.CantPlayAi);
        }
        sa.setXManaCostPaid(chosen.size());
        sa.getTargets().addAll(chosen);
        return yes();
    }

    /** Moonlight Hunt: every creature {@code DefinedDamagers} names deals its power to one target. */
    private static AiAbilityDecision allStrikeOne(final Player ai, final SpellAbility sa) {
        final SpellAbility strike = sa.getSubAbility();
        if (!quiet(ai) || !(ownMain(ai) || endOfTheirTurn(ai)) || strike == null) {
            return no(AiPlayDecision.AnotherTime);
        }
        final CardCollection pack = AbilityUtils.getDefinedCards(sa.getHostCard(), strike.getParam("DefinedDamagers"), strike);
        final int power = pack.stream().mapToInt(c -> Math.max(0, c.getNetPower())).sum();
        sa.resetTargets();
        final Card hit = power == 0 ? null : CardUtil.getValidCardsToTarget(sa).stream().filter(c -> c.getController().isOpponentOf(ai) && value(c) >= 120
                && c.canBeDestroyed() && ComputerUtilCombat.getEnoughDamageToKill(c, power, pack.get(0), false) <= power)
                .max((a, b) -> Integer.compare(value(a), value(b))).orElse(null);
        if (hit == null) {
            return no(AiPlayDecision.TargetingFailed);
        }
        sa.getTargets().add(hit);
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
