package forge.aiold.ability;

import forge.aiold.AiAbilityDecision;
import forge.aiold.AiPlayDecision;
import forge.aiold.ComputerUtilCard;
import forge.aiold.SpellAbilityAi;
import forge.game.Game;
import forge.game.card.Card;
import forge.game.card.CardLists;
import forge.game.card.CardPredicates;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.zone.ZoneType;

import java.util.List;

public class HauntAi extends SpellAbilityAi {

    @Override
    protected AiAbilityDecision doTriggerNoCost(Player ai, SpellAbility sa, boolean mandatory) {
        final Card card = sa.getHostCard();
        final Game game = ai.getGame();
        if (sa.usesTargeting() && !card.isToken()) {
            final List<Card> creats = CardLists.filter(game.getCardsIn(ZoneType.Battlefield),
                    CardPredicates.CREATURES);

            // nothing to haunt
            if (creats.isEmpty()) {
                return new AiAbilityDecision(0, AiPlayDecision.CantPlayAi);
            }

            final List<Card> oppCreats = CardLists.filterControlledBy(creats, ai.getOpponents());
            sa.getTargets().add(ComputerUtilCard.getWorstCreatureAI(oppCreats.isEmpty() ? creats : oppCreats));
        }
        return new AiAbilityDecision(100, AiPlayDecision.WillPlay);
    }
}