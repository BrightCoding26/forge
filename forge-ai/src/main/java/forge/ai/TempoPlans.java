package forge.ai;

import static forge.ai.TaughtCards.no;
import static forge.ai.TaughtCards.ownMain;
import static forge.ai.TaughtCards.yes;

import java.util.Comparator;

import forge.ai.ability.Threatened;
import forge.game.ability.AbilityUtils;
import forge.game.ability.ApiType;
import forge.game.card.Card;
import forge.game.card.CardCollection;
import forge.game.card.CardLists;
import forge.game.card.CardUtil;
import forge.game.card.CounterEnumType;
import forge.game.combat.Combat;
import forge.game.keyword.Keyword;
import forge.game.phase.PhaseHandler;
import forge.game.phase.PhaseType;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.zone.ZoneType;

/**
 * Spells of which the moment or the X is everything: Silence in the opponent's upkeep, a doubled power once the blocks are
 * known, an X that is the mana value of what it takes. Found with the card lab: the strong cards that the AI held in hand in
 * every position. Like in {@link TaughtCards}, null means "no opinion", and nothing here may draw from the RNG.
 */
public final class TempoPlans {
    private TempoPlans() {
    }

    static AiAbilityDecision spell(final Player ai, final SpellAbility sa) {
        if (silences(sa)) {
            return silence(ai, sa);
        }
        if (sa.getApi() == ApiType.Pump && sa.usesTargeting()
                && ("Double".equals(sa.getParam("NumAtt")) || "+X".equals(sa.getParam("NumAtt")) && "Targeted$CardPower".equals(sa.getSVar("X"))) // Onward
                && (sa.getSubAbility() == null || sa.getSubAbility().getApi() != ApiType.Fight)) { // Dragonclaw Strike is removal
            return doublePower(ai, sa);
        }
        if (isTeamCantrip(sa)) {
            return teamCantrip(ai, sa);
        }
        if (sa.getApi() == ApiType.Destroy && sa.costHasManaX() && "X".equals(sa.getParam("TargetMin")) && "X".equals(sa.getParam("TargetMax"))) {
            return destroyX(ai, sa);
        }
        if (takesByManaValue(sa)) {
            return takeByManaValue(ai, sa);
        }
        if (sa.getApi() == ApiType.Draw && !sa.costHasManaX() && sa.getParamOrDefault("NumCards", "1").matches("[5-9]")) {
            return drawMany(ai, sa, Integer.parseInt(sa.getParam("NumCards")));
        }
        if (Trade.buysTokens(sa)) {
            return Trade.goodForTokens(ai, sa) ? yes() : no(AiPlayDecision.CostNotAcceptable);
        }
        if (sa.getSubAbility() != null && sa.getApi() != ApiType.Counter && sa.getSubAbility().getApi() == ApiType.Counter
                && !sa.usesTargeting() && sa.getSubAbility().usesTargeting() && sa.getSubAbility().hasParam("UnlessCost")) {
            return counterLater(ai, sa, sa.getSubAbility());
        }
        switch (sa.getHostCard().getName()) {
        case "Finale of Revelation":
            return finaleOfRevelation(ai, sa);
        case "Run Away Together":
            return runAwayTogether(ai, sa);
        case "Crashing Wave":
            return crashingWave(ai, sa);
        case "Lost in the Maze":
            return lostInTheMaze(ai, sa);
        default:
            return LooseEnds.spell(ai, sa);
        }
    }

    private static boolean quiet(final Player ai) {
        return ai.getGame().getStack().isEmpty();
    }

    // -- their upkeep ------------------------------------------------------------------------

    private static boolean silences(final SpellAbility sa) {
        return sa.getApi() == ApiType.Effect && "BeginningOfOppTurn".equals(sa.getParam("AILogic"));
    }

    /** A spell that takes the turn that has just begun from the opponent. All others wait there for something to see. */
    public static boolean isForTheirUpkeep(final Player ai, final SpellAbility sa) {
        if (sa.getHostCard() == null || !sa.isSpell() || !AiController.fixesCastVetoes(ai) || !ai.getGame().getPhaseHandler().getPlayerTurn().isOpponentOf(ai)) {
            return false;
        }
        final String name = sa.getHostCard().getName();
        return silences(sa) || name.equals("Time Stop") || name.equals("Discontinuity");
    }

    /** "Your opponents can't cast spells this turn": a turn of theirs without a spell, when they have some to cast. */
    private static AiAbilityDecision silence(final Player ai, final SpellAbility sa) {
        final PhaseHandler ph = ai.getGame().getPhaseHandler();
        final Player opp = ph.getPlayerTurn();
        if (!quiet(ai) || !opp.isOpponentOf(ai) || !ph.is(PhaseType.UPKEEP) || opp.getCardsIn(ZoneType.Hand).size() < 2 || opp.getLandsInPlay().size() < 2) {
            return no(AiPlayDecision.AnotherTime);
        }
        if (sa.usesTargeting()) {
            sa.resetTargets();
            if (!sa.canTarget(opp)) {
                return no(AiPlayDecision.TargetingFailed);
            }
            sa.getTargets().add(opp);
        }
        return yes();
    }

    // -- combat ------------------------------------------------------------------------------

    /** Bulk Up, Unleash Fury: for the last points of damage, a hard hit that nobody blocks, or a fight that it turns. */
    private static AiAbilityDecision doublePower(final Player ai, final SpellAbility sa) {
        final PhaseHandler ph = ai.getGame().getPhaseHandler();
        final Combat combat = ph.getCombat();
        if (combat == null || !ph.is(PhaseType.COMBAT_DECLARE_BLOCKERS) || !quiet(ai)) {
            return no(AiPlayDecision.AnotherTime);
        }
        Card best = null;
        int most = 0;
        int through = 0;
        for (final Card c : combat.getAttackers()) {
            if (c.getController().equals(ai) && combat.isUnblocked(c)) {
                through += hits(c) * c.getNetPower();
            }
        }
        sa.resetTargets();
        for (final Card c : CardLists.filter(CardUtil.getValidCardsToTarget(sa), c -> c.getController().equals(ai) && c.getNetPower() > 0)) {
            int worth = 0;
            if (combat.isAttacking(c) && combat.isUnblocked(c)) {
                final int more = hits(c) * c.getNetPower();
                final Player opp = combat.getDefenderPlayerByAttacker(c);
                worth = opp != null && through + more >= opp.getLife() ? 1000 : more >= 4 ? 30 * more : 0;
            } else if (combat.isAttacking(c) || combat.isBlocking(c)) {
                for (final Card foe : combat.isAttacking(c) ? combat.getBlockers(c) : combat.getAttackersBlockedBy(c)) {
                    final int needed = ComputerUtilCombat.getDamageToKill(foe, false);
                    if (c.getNetPower() < needed && 2 * c.getNetPower() >= needed && !foe.hasKeyword(Keyword.INDESTRUCTIBLE) && !c.hasKeyword(Keyword.DEATHTOUCH)) {
                        worth = Math.max(worth, Trade.value(foe) - 30);
                    }
                }
            }
            if (worth > most) {
                most = worth;
                best = c;
            }
        }
        if (most < 110) {
            return no(AiPlayDecision.AnotherTime);
        }
        sa.getTargets().add(best);
        return yes();
    }

    private static int hits(final Card c) {
        return c.hasDoubleStrike() ? 2 : 1;
    }

    private static boolean isTeamCantrip(final SpellAbility sa) {
        return sa.getApi() == ApiType.PumpAll && sa.getHostCard().isSorcery() && sa.getHostCard().getCMC() <= 2 && !sa.isCurse()
                && sa.getParamOrDefault("ValidCards", "").matches("Creature\\.YouCtrl") && sa.getSubAbility() != null
                && sa.getSubAbility().getApi() == ApiType.Draw && !sa.getSubAbility().usesTargeting();
    }

    /** Crash Through, Warlord's Fury: a card for one mana, and the attack is better for it. */
    private static AiAbilityDecision teamCantrip(final Player ai, final SpellAbility sa) {
        if (!ownMain(ai) || !quiet(ai) || ai.getCardsIn(ZoneType.Library).size() < 5) {
            return no(AiPlayDecision.AnotherTime);
        }
        final boolean attacks = ai.getCreaturesInPlay().anyMatch(c -> !c.isTapped() && !c.isSick() && c.getNetPower() > 0);
        return attacks || ai.getGame().getPhaseHandler().is(PhaseType.MAIN2) ? yes() : no(AiPlayDecision.WaitForMain2);
    }

    // -- X -----------------------------------------------------------------------------------

    /** By Force: as many as there are, and no more mana than that takes. */
    private static AiAbilityDecision destroyX(final Player ai, final SpellAbility sa) {
        if (!quiet(ai) || !ownMain(ai)) {
            return no(AiPlayDecision.AnotherTime);
        }
        final int most = ComputerUtilCost.setMaxXValue(sa, ai, false);
        sa.resetTargets();
        final CardCollection theirs = CardLists.filter(CardUtil.getValidCardsToTarget(sa), c -> c.getController().isOpponentOf(ai) && c.canBeDestroyed());
        theirs.sort(Comparator.comparingInt((Card c) -> -Trade.value(c)).thenComparingInt(Card::getId));
        final int x = Math.min(most, theirs.size());
        int worth = 0;
        for (final Card c : theirs.subList(0, x)) {
            worth += Trade.value(c);
        }
        if (x < 1 || worth < 130) {
            return no(AiPlayDecision.MissingNeededCards);
        }
        sa.setXManaCostPaid(x);
        for (final Card c : theirs.subList(0, x)) {
            if (sa.canTarget(c)) {
                sa.getTargets().add(c);
            }
        }
        return sa.isTargetNumberValid() ? yes() : no(AiPlayDecision.TargetingFailed);
    }

    private static boolean takesByManaValue(final SpellAbility sa) {
        return sa.costHasManaX() && sa.usesTargeting() && !sa.hasParam("TargetMax")
                && (sa.getApi() == ApiType.Destroy || sa.getApi() == ApiType.ChangeZone && "Battlefield".equals(sa.getParam("Origin")) && "Exile".equals(sa.getParam("Destination")))
                && (sa.getParamOrDefault("ValidTgts", "").matches(".*cmc(LE|EQ)X.*") || byColors(sa)) && "Count$xPaid".equals(sa.getSVar("X"));
    }

    /** Prismatic Ending: "if its mana value is less than or equal to the number of colors of mana spent". */
    private static boolean byColors(final SpellAbility sa) {
        return sa.getParamOrDefault("ConditionPresent", "").endsWith("cmcLEY") && "Count$Converge".equals(sa.getSVar("Y"));
    }

    /** March of Otherworldly Light, Prismatic Ending, Disembowel: the best permanent that the mana reaches, for just as much as that takes. */
    private static AiAbilityDecision takeByManaValue(final Player ai, final SpellAbility sa) {
        final PhaseHandler ph = ai.getGame().getPhaseHandler();
        if (!quiet(ai) || !(sa.getHostCard().isInstant() || ownMain(ai))) {
            return no(AiPlayDecision.AnotherTime);
        }
        final int most = ComputerUtilCost.setMaxXValue(sa, ai, false);
        Card best = null;
        int forX = 0;
        for (int x = 0; x <= most; x++) {
            sa.setXManaCostPaid(x);
            final int reach = byColors(sa) ? ComputerUtilMana.getConvergeCount(sa, ai) : x;
            for (final Card c : CardUtil.getValidCardsToTarget(sa)) {
                if (c.getController().isOpponentOf(ai) && c.getCMC() <= reach && (best == null || Trade.value(c) > Trade.value(best))
                        && (sa.getApi() != ApiType.Destroy || c.canBeDestroyed())) {
                    best = c;
                    forX = x;
                }
            }
        }
        sa.resetTargets();
        // a token or a mana rock is not worth a removal spell before the attack asks for it
        if (best == null || Trade.value(best) < 130 && !best.isPlaneswalker()) {
            return no(AiPlayDecision.TargetingFailed);
        }
        sa.setXManaCostPaid(forX);
        final boolean biggerComes = !ph.isPlayerTurn(ai) && !ph.is(PhaseType.END_OF_TURN) && !(ph.inCombat() && ph.getCombat().isAttacking(best));
        if (biggerComes || !ComputerUtilCard.useRemovalNow(sa, best, 0, ZoneType.Exile)) {
            return no(AiPlayDecision.AnotherTime);
        }
        sa.getTargets().add(best);
        return yes();
    }

    /** Overflowing Insight: seven cards are worth it also when one or two of them must be discarded again. */
    private static AiAbilityDecision drawMany(final Player ai, final SpellAbility sa, final int count) {
        if (!ai.getGame().getPhaseHandler().is(PhaseType.MAIN2, ai) || !quiet(ai)) {
            return sa.getHostCard().isInstant() ? null : no(AiPlayDecision.WaitForMain2);
        }
        final int hand = ai.getCardsIn(ZoneType.Hand).size() - (sa.getHostCard().isInZone(ZoneType.Hand) ? 1 : 0);
        if (ai.getCardsIn(ZoneType.Library).size() < count + 3 || ai.getMaxHandSize() - hand < count - 3) {
            return null;
        }
        if (sa.usesTargeting()) {
            sa.resetTargets();
            if (!sa.canTarget(ai)) {
                return null;
            }
            sa.getTargets().add(ai);
        }
        return yes();
    }

    /** With ten mana for X it is a new hand without a limit; before that a plain "draw X cards". */
    private static AiAbilityDecision finaleOfRevelation(final Player ai, final SpellAbility sa) {
        if (!ai.getGame().getPhaseHandler().is(PhaseType.MAIN2, ai) || !quiet(ai)) {
            return no(AiPlayDecision.WaitForMain2);
        }
        final int most = ComputerUtilCost.setMaxXValue(sa, ai, false);
        final int room = ai.getMaxHandSize() - ai.getCardsIn(ZoneType.Hand).size() + 1;
        final int library = ai.getCardsIn(ZoneType.Library).size();
        final int x = most >= 10 && library + ai.getCardsIn(ZoneType.Graveyard).size() > most + 5 ? most : Math.min(Math.min(most, room), library - 3);
        if (x < 3) {
            return no(AiPlayDecision.CantAffordX);
        }
        sa.setXManaCostPaid(x);
        return yes();
    }

    // -- others ------------------------------------------------------------------------------

    /** Swallowed by Leviathan: "choose target spell. Surveil 2, then counter it unless its controller pays". */
    private static AiAbilityDecision counterLater(final Player ai, final SpellAbility sa, final SpellAbility counter) {
        if (quiet(ai)) {
            return no(AiPlayDecision.AnotherTime);
        }
        final SpellAbility top = ComputerUtilAbility.getTopSpellAbilityOnStack(ai.getGame(), counter);
        counter.resetTargets();
        if (top == null || !top.isSpell() || !top.getActivatingPlayer().isOpponentOf(ai) || !top.isCounterableBy(counter)
                || !counter.canTargetSpellAbility(top) || top.getHostCard().getCMC() < 2) {
            return no(AiPlayDecision.TargetingFailed);
        }
        final int price = AbilityUtils.calculateAmount(sa.getHostCard(), counter.getParam("UnlessCost"), counter) + (sa.getApi() == ApiType.Surveil ? 1 : 0);
        if (price <= ComputerUtilMana.getAvailableManaEstimate(top.getActivatingPlayer())) {
            return no(AiPlayDecision.CantAfford);
        }
        counter.getTargets().add(top);
        return yes();
    }

    /** Two creatures of different players go home: theirs must be worth more, or the AI's own one is lost anyway. */
    private static AiAbilityDecision runAwayTogether(final Player ai, final SpellAbility sa) {
        final PhaseHandler ph = ai.getGame().getPhaseHandler();
        sa.resetTargets();
        final CardCollection all = CardUtil.getValidCardsToTarget(sa);
        final CardCollection mine = CardLists.filter(all, c -> c.getController().equals(ai) && c.getOwner().equals(ai) && !c.isToken());
        final CardCollection theirs = CardLists.filter(all, c -> c.getController().isOpponentOf(ai) && (c.isToken() || c.getCMC() >= 3 || c.hasCounters()));
        if (mine.isEmpty() || theirs.isEmpty()) {
            return no(AiPlayDecision.TargetingFailed);
        }
        final CardCollection lost = Threatened.among(ai, null, mine);
        final Card own = !lost.isEmpty() ? lost.getFirst() : mine.stream().min(Comparator.comparingInt((Card c) -> c.getCMC()
                - (Rescue.entersWithAGift(c) ? 3 : 0)).thenComparingInt(Card::getId)).orElse(null);
        final Card foe = ComputerUtilCard.getBestCreatureAI(theirs);
        final boolean now = !lost.isEmpty() || quiet(ai) && ph.is(PhaseType.MAIN1, ai);
        if (!now || own == null || lost.isEmpty() && !foe.isToken() && foe.getCMC() < own.getCMC() + (Rescue.entersWithAGift(own) ? 0 : 2)) {
            return no(AiPlayDecision.AnotherTime);
        }
        sa.getTargets().add(own);
        if (!sa.canTarget(foe)) {
            sa.resetTargets();
            return no(AiPlayDecision.TargetingFailed);
        }
        sa.getTargets().add(foe);
        return yes();
    }

    /** Their creatures that could block or attack. */
    private static CardCollection ready(final Player ai, final SpellAbility sa) {
        final CardCollection out = CardLists.filter(ai.getOpponents().getCreaturesInPlay(), c -> !c.isTapped() && c.canBeTargetedBy(sa) && c.getNetPower() > 0
                && c.canReceiveCounters(CounterEnumType.STUN));
        out.sort(Comparator.comparingInt((Card c) -> -Trade.value(c)).thenComparingInt(Card::getId));
        return out;
    }

    /** "Tap up to X target creatures, then distribute three stun counters among tapped creatures your opponents control." */
    private static AiAbilityDecision crashingWave(final Player ai, final SpellAbility sa) {
        if (!quiet(ai) || !ai.getGame().getPhaseHandler().is(PhaseType.MAIN1, ai)) {
            return no(AiPlayDecision.AnotherTime);
        }
        final CardCollection theirs = ready(ai, sa);
        final int x = Math.min(Math.min(3, theirs.size()), ComputerUtilCost.setMaxXValue(sa, ai, false));
        if (x < 1 || Trade.value(theirs.getFirst()) < 160) {
            return no(AiPlayDecision.TargetingFailed);
        }
        sa.setXManaCostPaid(x);
        sa.resetTargets();
        for (final Card c : theirs.subList(0, x)) {
            if (sa.canTarget(c)) {
                sa.getTargets().add(c);
            }
        }
        return sa.getTargets().isEmpty() ? no(AiPlayDecision.TargetingFailed) : yes();
    }

    /** "When this enters, tap X target creatures. Put a stun counter on each that you don't control." Before their attack, or before a big one of its own. */
    static int mazeX(final Player ai, final SpellAbility sa) {
        final PhaseHandler ph = ai.getGame().getPhaseHandler();
        if (!quiet(ai)) {
            return 0;
        }
        final CardCollection theirs = CardLists.filter(ready(ai, sa), c -> ph.isPlayerTurn(ai) || !c.isSick() || c.hasKeyword(Keyword.HASTE));
        final int x = Math.min(theirs.size(), ComputerUtilCost.setMaxXValue(sa, ai, false));
        final int stopped = theirs.subList(0, x).stream().mapToInt(Card::getNetPower).sum();
        if (ph.is(PhaseType.COMBAT_BEGIN) && ph.getPlayerTurn().isOpponentOf(ai)) {
            return stopped >= 5 ? x : 0;
        }
        final int attack = ai.getCreaturesInPlay().stream().filter(c -> !c.isTapped() && !c.isSick()).mapToInt(Card::getNetPower).sum();
        return ph.is(PhaseType.MAIN1, ai) && x == theirs.size() && x > 0 && (attack >= 8 || attack >= ai.getWeakestOpponent().getLife()) ? x : 0;
    }

    private static AiAbilityDecision lostInTheMaze(final Player ai, final SpellAbility sa) {
        final int x = mazeX(ai, sa);
        if (x < 1) {
            return no(AiPlayDecision.AnotherTime);
        }
        sa.setXManaCostPaid(x);
        return yes();
    }
}
