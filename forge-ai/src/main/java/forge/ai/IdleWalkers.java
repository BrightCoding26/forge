package forge.ai;

import forge.ai.simulation.VetoLog;
import forge.game.ability.ApiType;
import forge.game.card.Card;
import forge.game.card.CardCollection;
import forge.game.card.CardLists;
import forge.game.card.CardUtil;
import forge.game.card.CounterEnumType;
import forge.game.cost.CostPart;
import forge.game.cost.CostPutCounter;
import forge.game.phase.PhaseType;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.zone.ZoneType;

/**
 * A planeswalker that is not used in a turn has wasted it: the loyalty alone is worth something. Every ability is judged on
 * what it does, so one that does little right now was refused, and with it the loyalty. This is asked only when the AI has
 * nothing left to do in its second main phase: the best ability of an unused planeswalker that adds loyalty and does no harm.
 */
final class IdleWalkers {
    private IdleWalkers() {
    }

    static SpellAbility choose(final Player ai) {
        if (!ai.getGame().getPhaseHandler().is(PhaseType.MAIN2, ai) || !ai.getGame().getStack().isEmpty()) {
            return null;
        }
        SpellAbility best = null;
        int bestValue = 0;
        for (final Card walker : ai.getPlaneswalkersInPlay()) {
            for (final SpellAbility sa : walker.getSpellAbilities()) {
                if (!sa.isPwAbility() || !costsNothing(sa)) {
                    continue;
                }
                sa.setActivatingPlayer(ai);
                final int value = value(ai, sa);
                if (value > bestValue && sa.canPlay() && ComputerUtilCost.canPayCost(sa, ai, false)) {
                    best = sa;
                    bestValue = value;
                }
            }
        }
        if (best == null || !aim(ai, best)) {
            return null;
        }
        VetoLog.note(ai, "idle-planeswalker | " + best.getHostCard().getName());
        return best;
    }

    private static boolean costsNothing(final SpellAbility sa) {
        for (final CostPart part : sa.getPayCosts().getCostParts()) {
            if (!(part instanceof CostPutCounter add) || !add.getCounter().is(CounterEnumType.LOYALTY)) {
                return false;
            }
        }
        return sa.getPayCosts().hasSpecificCostType(CostPutCounter.class);
    }

    /** What it does, 0 when it could do harm or needs more thought than this. */
    private static int value(final Player ai, final SpellAbility root) {
        int value = 1; // the loyalty
        for (SpellAbility sa = root; sa != null; sa = sa.getSubAbility()) {
            final int part = part(ai, root, sa);
            if (part < 0) {
                return 0;
            }
            value += part;
        }
        return value;
    }

    private static int part(final Player ai, final SpellAbility root, final SpellAbility sa) {
        final ApiType api = sa.getApi();
        final boolean toOpponents = String.valueOf(sa.getParam("Defined")).contains("Opponent");
        if (api == null) {
            return -1;
        }
        switch (api) {
        case Token:
        case MakeCard:
            return 5;
        case Draw:
            return ai.getCardsIn(ZoneType.Library).size() > 5 ? 5 : -1;
        case Dig:
            return sa.usesTargeting() || ai.getCardsIn(ZoneType.Library).size() > 10 ? 4 : -1;
        case PutCounter:
        case PutCounterAll:
        case DealDamage:
            return sa.hasParam("Defined") && !toOpponents && !"Targeted".equals(sa.getParam("Defined")) ? -1 : 4;
        case Discard:
            if (toOpponents) {
                return 3;
            }
            if (sa.getParent() != null && sa.getParent().getApi() == ApiType.Draw && !sa.usesTargeting()) {
                return 0; // draw, then discard
            }
            return ai.getCardsIn(ZoneType.Hand).isEmpty() && !sa.usesTargeting() ? 3 : -1;
        case LoseLife:
            return toOpponents ? 3 : !sa.usesTargeting() && ai.getLife() > 8 ? 0 : -1;
        case GainLife:
        case Scry:
        case Surveil:
        case Proliferate:
            return 2;
        case Mill:
            return toOpponents || sa.usesTargeting() ? 1 : ai.getCardsIn(ZoneType.Library).size() > 20 ? 1 : -1;
        case ChangeZone:
            return root == sa && !sa.usesTargeting() && ("Library".equals(sa.getParam("Origin")) || "Hand".equals(sa.getParam("Origin"))) ? 4
                    : root == sa ? -1 : 0;
        case Effect:
        case Pump:
        case PumpAll:
        case Animate:
        case AnimateAll:
        case Untap:
        case Tap:
        case Attach:
        case Mana:
            return 1;
        case PeekAndReveal:
        case DelayedTrigger:
        case ImmediateTrigger:
        case Cleanup:
            return 0;
        default:
            return -1;
        }
    }

    /** False when a target is asked for and there is none that makes sense. */
    private static boolean aim(final Player ai, final SpellAbility root) {
        for (SpellAbility sa = root; sa != null; sa = sa.getSubAbility()) {
            if (!sa.usesTargeting()) {
                continue;
            }
            sa.resetTargets();
            final ApiType api = sa.getApi();
            final boolean harm = sa.isCurse() || api == ApiType.DealDamage || api == ApiType.Tap || api == ApiType.Mill || api == ApiType.Dig;
            final Player other = ai.getWeakestOpponent();
            if (harm && other != null && sa.canTarget(other)) {
                sa.getTargets().add(other);
                continue;
            }
            if (harm || api == ApiType.PutCounter || api == ApiType.Pump || api == ApiType.Untap || api == ApiType.Attach) {
                final CardCollection cards = CardLists.filter(CardUtil.getValidCardsToTarget(sa),
                        c -> c.isCreature() && c.getController().isOpponentOf(ai) == harm && (api != ApiType.Untap || c.isTapped()));
                if (!cards.isEmpty()) {
                    sa.getTargets().add(ComputerUtilCard.getBestCreatureAI(cards));
                }
            }
            if (!sa.isTargetNumberValid()) {
                return false;
            }
        }
        return true;
    }
}
