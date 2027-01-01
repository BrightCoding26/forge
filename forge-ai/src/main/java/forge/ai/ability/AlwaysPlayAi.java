package forge.ai.ability;

import forge.ai.AiAbilityDecision;
import forge.ai.AiController;
import forge.ai.AiPlayDecision;
import forge.ai.ComputerUtilCard;
import forge.ai.SpellAbilityAi;
import forge.game.ability.ApiType;
import forge.game.card.Card;
import forge.game.card.CardUtil;
import forge.game.player.Player;
import forge.game.player.PlayerActionConfirmMode;
import forge.game.spellability.SpellAbility;

import java.util.Map;

public class AlwaysPlayAi extends SpellAbilityAi {
    /* (non-Javadoc)
     * @see forge.card.abilityfactory.SpellAiLogic#canPlayAI(forge.game.player.Player, java.util.Map, forge.card.spellability.SpellAbility)
     */
    @Override
    protected AiAbilityDecision canPlay(Player aiPlayer, SpellAbility sa) {
        if (sa.getApi() == ApiType.MakeCard && sa.usesTargeting() && AiController.fixesCastVetoes(aiPlayer)) {
            // Bind to Secrecy: "conjure a duplicate of target creature card": without a target it was chosen and never cast
            sa.resetTargets();
            final Card best = ComputerUtilCard.getBestAI(CardUtil.getValidCardsToTarget(sa));
            if (best == null) {
                return new AiAbilityDecision(0, AiPlayDecision.TargetingFailed);
            }
            sa.getTargets().add(best);
        }
        if (sa.getApi() == ApiType.Heist && sa.usesTargeting() && AiController.fixesCastVetoes(aiPlayer)) {
            sa.resetTargets();
            final Player foe = aiPlayer.getWeakestOpponent();
            if (!sa.canTarget(foe)) {
                return new AiAbilityDecision(0, AiPlayDecision.TargetingFailed);
            }
            sa.getTargets().add(foe);
        }
        return new AiAbilityDecision(100, AiPlayDecision.WillPlay);
    }

    @Override
    public boolean confirmAction(Player player, SpellAbility sa, PlayerActionConfirmMode mode, String message, Map<String, Object> params) {
        return true;
    }
}
