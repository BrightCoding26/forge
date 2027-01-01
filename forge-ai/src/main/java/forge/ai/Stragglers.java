package forge.ai;

import static forge.ai.TaughtCards.no;
import static forge.ai.TaughtCards.ownMain;
import static forge.ai.TaughtCards.yes;

import java.util.Comparator;
import java.util.List;

import forge.game.card.Card;
import forge.game.card.CardCollection;
import forge.game.card.CardLists;
import forge.game.card.CardUtil;
import forge.game.combat.Combat;
import forge.game.combat.CombatUtil;
import forge.game.phase.PhaseHandler;
import forge.game.phase.PhaseType;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.spellability.SpellAbilityStackInstance;
import forge.game.zone.ZoneType;

/**
 * The last single cards without a rule of the night of the card lab. Null means "no opinion", and nothing here may draw from
 * the RNG.
 */
final class Stragglers {
    private Stragglers() {
    }

    static AiAbilityDecision spell(final Player ai, final SpellAbility sa) {
        switch (sa.getHostCard().getName()) {
        case "Glen Elendra's Answer":
            return answerAll(ai);
        case "Peer into the Abyss":
            return peerIntoTheAbyss(ai, sa);
        case "Crashing Wave":
            return crashingWave(ai, sa);
        case "Wheel of Potential":
            return quiet(ai) && ai.getGame().getPhaseHandler().is(PhaseType.MAIN2, ai) && ai.getCardsIn(ZoneType.Hand).size() <= 2
                    && ai.getCardsIn(ZoneType.Library).size() > 10 ? yes() : no(AiPlayDecision.AnotherTime);
        case "Roar of Challenge":
            return roarOfChallenge(ai, sa);
        case "Unnatural Moonrise":
            return moonrise(ai, sa);
        case "Anzrag's Rampage":
            return quiet(ai) && ownMain(ai) && LooseEnds.swing(ai, c -> c.isArtifact() && !c.getController().equals(ai) && c.canBeDestroyed()) >= 130
                    ? yes() : no(AiPlayDecision.AnotherTime);
        case "Mind Spiral":
            return mindSpiral(ai, sa);
        case "Quick Draw":
            return trick(ai, sa, 1, 1, List.of("First Strike"));
        case "Rookie Mistake":
            return trick(ai, sa, 0, 2, List.of());
        default:
            return null;
        }
    }

    private static boolean quiet(final Player ai) {
        return ai.getGame().getStack().isEmpty();
    }

    /** Glen Elendra's Answer: everything of the opponents on the stack is countered, and each of it leaves a Faerie. */
    private static AiAbilityDecision answerAll(final Player ai) {
        int worth = 0;
        for (final SpellAbilityStackInstance si : ai.getGame().getStack()) {
            final Player who = si.getActivatingPlayer();
            if (who != null && who.isOpponentOf(ai)) {
                worth += si.isSpell() && si.getSourceCard() != null ? 1 + si.getSourceCard().getCMC() : 1;
            }
        }
        return worth >= 4 ? yes() : no(AiPlayDecision.AnotherTime);
    }

    /** Half the library for half the life, when the other half is enough for the opponents' next attack. */
    private static AiAbilityDecision peerIntoTheAbyss(final Player ai, final SpellAbility sa) {
        final int left = ai.getLife() / 2;
        if (!quiet(ai) || !ai.getGame().getPhaseHandler().is(PhaseType.MAIN2, ai) || ai.getCardsIn(ZoneType.Library).size() < 20
                || ai.getCardsIn(ZoneType.Hand).size() > 5) {
            return no(AiPlayDecision.AnotherTime);
        }
        int power = 0;
        for (final Player foe : ai.getOpponents()) {
            power += foe.getCreaturesInPlay().stream().mapToInt(LooseEnds::power).sum();
        }
        if (left < 4 || power >= left) {
            return no(AiPlayDecision.CantPlayAi);
        }
        sa.resetTargets();
        return sa.canTarget(ai) && sa.getTargets().add(ai) ? yes() : no(AiPlayDecision.TargetingFailed);
    }

    /** Taps up to X creatures and keeps three of them, or one for three turns, from untapping. */
    private static AiAbilityDecision crashingWave(final Player ai, final SpellAbility sa) {
        final PhaseHandler ph = ai.getGame().getPhaseHandler();
        final boolean attack = ai.getCreaturesInPlay().anyMatch(LooseEnds::canAttackNow);
        if (!quiet(ai) || !ph.is(attack ? PhaseType.MAIN1 : PhaseType.MAIN2, ai)) {
            return no(AiPlayDecision.AnotherTime);
        }
        sa.setXManaCostPaid(3); // with X = 0 nothing is a target
        final CardCollection up = CardLists.filter(LooseEnds.theirs(ai, sa), c -> !c.isTapped() && LooseEnds.power(c) > 0);
        final int x = Math.max(0, Math.min(3, Math.min(up.size(), ComputerUtilMana.getAvailableManaEstimate(ai, true) - 2)));
        int held = 0;
        for (final Card c : up.subList(0, x)) {
            held += Trade.value(c);
        }
        for (final Player foe : ai.getOpponents()) {
            for (final Card c : foe.getCreaturesInPlay()) {
                held += c.isTapped() ? Trade.value(c) : 0;
            }
        }
        if (held < 130) {
            return no(AiPlayDecision.TargetingFailed);
        }
        sa.setXManaCostPaid(x);
        sa.resetTargets();
        for (final Card c : up.subList(0, x)) {
            sa.getTargets().add(c);
        }
        return yes();
    }

    /** All their creatures have to block the one that cannot be destroyed, and the others get through. */
    private static AiAbilityDecision roarOfChallenge(final Player ai, final SpellAbility sa) {
        if (!quiet(ai) || !ai.getGame().getPhaseHandler().is(PhaseType.MAIN1, ai)) {
            return no(AiPlayDecision.AnotherTime);
        }
        final CardCollection attackers = CardLists.filter(LooseEnds.mine(ai, sa), LooseEnds::canAttackNow);
        final Player foe = ai.getWeakestOpponent();
        final int all = attackers.stream().mapToInt(LooseEnds::power).sum();
        for (final Card c : attackers) {
            final CardCollection blockers = CardLists.filter(foe.getCreaturesInPlay(), b -> CombatUtil.canBlock(c, b));
            final int others = all - LooseEnds.power(c);
            final boolean kills = blockers.anyMatch(b -> Trade.value(b) >= 130 && LooseEnds.dies(b, LooseEnds.power(c), c));
            if (LooseEnds.power(c) >= 4 && !blockers.isEmpty() && (kills || blockers.size() >= 2 && others >= 4 || others >= foe.getLife())
                    && ComputerUtilCard.doesSpecifiedCreatureAttackAI(ai, c)) {
                return LooseEnds.aim(sa, c) ? yes() : no(AiPlayDecision.TargetingFailed);
            }
        }
        return no(AiPlayDecision.TargetingFailed);
    }

    /** +1/+0, trample and a card when it connects, for a creature that attacks and is not stopped. */
    private static AiAbilityDecision moonrise(final Player ai, final SpellAbility sa) {
        final SpellAbility pump = sa.getSubAbility();
        if (!quiet(ai) || !ai.getGame().getPhaseHandler().is(PhaseType.MAIN1, ai)) {
            return no(AiPlayDecision.AnotherTime);
        }
        final Player foe = ai.getWeakestOpponent();
        Card best = null;
        int most = 0;
        for (final Card c : LooseEnds.mine(ai, pump)) {
            if (!LooseEnds.canAttackNow(c)) {
                continue;
            }
            final int wall = foe.getCreaturesInPlay().stream().filter(b -> !b.isTapped() && CombatUtil.canBlock(c, b)).mapToInt(Card::getNetToughness).max().orElse(0);
            final int through = LooseEnds.power(c) + 1 - wall;
            if (through > most && ComputerUtilCard.doesSpecifiedCreatureAttackAI(ai, c)) {
                best = c;
                most = through;
            }
        }
        return best != null && LooseEnds.aim(pump, best) ? yes() : no(AiPlayDecision.TargetingFailed);
    }

    /** Three cards. Promising the gift also taps a creature; without a gift that part has no target. */
    private static AiAbilityDecision mindSpiral(final Player ai, final SpellAbility sa) {
        final SpellAbility tap = sa.getSubAbility();
        if (!quiet(ai) || !ai.getGame().getPhaseHandler().is(PhaseType.MAIN2, ai) || ai.getCardsIn(ZoneType.Library).size() < 8
                || ai.getCardsIn(ZoneType.Hand).size() > 5) {
            return no(AiPlayDecision.AnotherTime);
        }
        sa.resetTargets();
        tap.resetTargets();
        if (!sa.canTarget(ai)) {
            return no(AiPlayDecision.TargetingFailed);
        }
        sa.getTargets().add(ai);
        if (tap.getMinTargets() > 0) {
            final CardCollection foes = LooseEnds.theirs(ai, tap);
            if (foes.isEmpty() || !LooseEnds.aim(tap, foes.getFirst())) {
                return no(AiPlayDecision.TargetingFailed);
            }
        }
        return yes();
    }

    /** A combat trick whose second part is a bonus: on the strongest creature on the other side of the fight. */
    private static AiAbilityDecision trick(final Player ai, final SpellAbility sa, final int power, final int toughness, final List<String> keywords) {
        final PhaseHandler ph = ai.getGame().getPhaseHandler();
        final Combat combat = ph.getCombat();
        final SpellAbility second = sa.getSubAbility();
        if (!quiet(ai) || combat == null || !ph.is(PhaseType.COMBAT_DECLARE_BLOCKERS)) {
            return no(AiPlayDecision.AnotherTime);
        }
        for (final Card c : LooseEnds.mine(ai, sa)) {
            if (!combat.isAttacking(c) && !combat.isBlocking(c)) {
                continue;
            }
            final CardCollection against = new CardCollection(combat.isAttacking(c) ? combat.getBlockers(c) : combat.getAttackersBlockedBy(c));
            if (against.isEmpty() || !ComputerUtilCard.shouldPumpCard(ai, sa, c, toughness, power, keywords)) {
                continue;
            }
            second.resetTargets();
            if (!LooseEnds.aim(sa, c)) {
                return no(AiPlayDecision.TargetingFailed);
            }
            if (second.canTarget(ai.getWeakestOpponent())) {
                second.getTargets().add(ai.getWeakestOpponent());
                return yes();
            }
            final Card foe = CardUtil.getValidCardsToTarget(second).stream().filter(against::contains)
                    .max(Comparator.comparingInt(LooseEnds::power).thenComparingInt((Card o) -> -o.getId())).orElse(null);
            return foe != null && LooseEnds.aim(second, foe) ? yes() : no(AiPlayDecision.TargetingFailed);
        }
        return no(AiPlayDecision.TargetingFailed);
    }
}
