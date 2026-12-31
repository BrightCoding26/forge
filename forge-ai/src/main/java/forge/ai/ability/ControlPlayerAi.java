package forge.ai.ability;

import forge.ai.*;
import forge.game.phase.PhaseHandler;
import forge.game.phase.PhaseType;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.zone.ZoneType;

/**
 * "You control target player during their next turn." What the AI then does with that turn is in ControlledTurn: the
 * opponent loses it. So it is worth about what taking an extra turn is, as long as the opponent had something to do.
 * Without the fork's fixes this stays what it was, an ability the AI cannot play.
 */
public class ControlPlayerAi extends CannotPlayAi {
    @Override
    protected AiAbilityDecision canPlay(final Player ai, final SpellAbility sa) {
        if (!AiController.fixesCastVetoes(ai)) {
            return super.canPlay(ai, sa);
        }
        final PhaseHandler ph = ai.getGame().getPhaseHandler();
        if (!ph.is(PhaseType.MAIN2, ai)) {
            return new AiAbilityDecision(0, AiPlayDecision.WaitForMain2);
        }
        final Player victim = aim(ai, sa);
        if (victim == null) {
            return new AiAbilityDecision(0, AiPlayDecision.TargetingFailed);
        }
        final int creatures = victim.getCreaturesInPlay().size();
        // only their combat: worth it when an attack is coming; the whole turn: when there is anything to lose
        final boolean worth = sa.hasParam("Combat") ? creatures >= 2 || ComputerUtil.aiLifeInDanger(ai, false, 0)
                : creatures >= 1 || !victim.getCardsIn(ZoneType.Hand).isEmpty();
        return worth ? new AiAbilityDecision(100, AiPlayDecision.WillPlay) : new AiAbilityDecision(0, AiPlayDecision.CantPlayAi);
    }

    @Override
    public AiAbilityDecision chkDrawback(final Player ai, final SpellAbility sa) {
        if (!AiController.fixesCastVetoes(ai)) {
            return super.chkDrawback(ai, sa);
        }
        return !sa.usesTargeting() || aim(ai, sa) != null ? new AiAbilityDecision(100, AiPlayDecision.WillPlay)
                : new AiAbilityDecision(0, AiPlayDecision.TargetingFailed);
    }

    @Override
    protected AiAbilityDecision doTriggerNoCost(final Player ai, final SpellAbility sa, final boolean mandatory) {
        if (AiController.fixesCastVetoes(ai) && (!sa.usesTargeting() || aim(ai, sa) != null)) {
            return new AiAbilityDecision(100, AiPlayDecision.WillPlay);
        }
        return super.doTriggerNoCost(ai, sa, mandatory);
    }

    private static Player aim(final Player ai, final SpellAbility sa) {
        if (!sa.usesTargeting()) {
            return ai.getWeakestOpponent();
        }
        sa.resetTargets();
        for (final Player opp : ai.getOpponents()) {
            if (sa.canTarget(opp)) {
                sa.getTargets().add(opp);
                return opp;
            }
        }
        return null;
    }
}
