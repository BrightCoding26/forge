package forge.ai;

import forge.game.card.Card;
import forge.game.card.CardCollection;
import forge.game.card.CardLists;
import forge.game.player.Player;
import forge.game.zone.ZoneType;

/**
 * The chapter with which a Saga with "read ahead" begins. It was always the first one: The Cruelty of Gix took a card from the
 * opponent's hand while a 12/12 lay in a graveyard that its third chapter would have put into play at once.
 */
public final class SagaPlans {
    private SagaPlans() {
    }

    /** Never less than 1, and 1 for every Saga that is not known here. */
    public static int startAt(final Player ai, final Card saga) {
        final CardCollection hand = CardLists.filter(ai.getCardsIn(ZoneType.Hand), c -> c != saga);
        final Player foe = ai.getWeakestOpponent();
        switch (saga.getName()) {
        case "The Cruelty of Gix": { // their best creature card from the hand; any card for 3 life; a creature from a graveyard
            final int best = bestCreature(ai.getGame().getCardsIn(ZoneType.Graveyard));
            if (best >= 220 || best >= 150 && ai.getLife() <= 8) {
                return 3;
            }
            return foe.getCardsIn(ZoneType.Hand).isEmpty() && ai.getLife() > 6 ? 2 : 1;
        }
        case "Braids's Frightful Return": { // a creature for a discard; a creature card returns; they sacrifice or the AI draws
            final boolean spare = ai.getCreaturesInPlay().anyMatch(c -> Trade.value(c) <= 60);
            if (spare && !foe.getCardsIn(ZoneType.Hand).isEmpty()) {
                return 1;
            }
            return bestCreature(ai.getCardsIn(ZoneType.Graveyard)) >= 100 ? 2 : 3;
        }
        case "Founding the Third Path": { // a small spell from the hand for nothing; mill four; an instant or sorcery from the graveyard again
            if (hand.anyMatch(c -> (c.isInstant() || c.isSorcery()) && c.getCMC() >= 1 && c.getCMC() <= 2)) {
                return 1;
            }
            return ai.getCardsIn(ZoneType.Graveyard).anyMatch(c -> (c.isInstant() || c.isSorcery()) && c.getCMC() >= 3) ? 3 : 2;
        }
        case "The Elder Dragon War": { // 2 damage to each creature and opponent; new cards for old ones; a 4/4 flying Dragon
            return LooseEnds.swing(ai, c -> LooseEnds.dies(c, 2, saga)) >= 60 || foe.getLife() <= 2 ? 1 : 3;
        }
        case "The World Spell": { // a permanent from the top seven, twice; two permanents from the hand
            final int most = CardLists.filter(hand, c -> c.isPermanent() && !c.isLand() && !c.isSaga()).stream().map(Card::getCMC)
                    .sorted(java.util.Comparator.reverseOrder()).limit(2).mapToInt(Integer::intValue).sum();
            return most >= 9 ? 3 : 1;
        }
        case "Urza Assembles the Titans": // scry 4 and maybe a planeswalker; a planeswalker from the hand; twice the loyalty abilities
            return hand.anyMatch(c -> c.isPlaneswalker() && c.getCMC() <= 6) ? 2 : 1;
        case "The Phasing of Zhalfir": // something phases out, twice; every creature becomes a 2/2
            return LooseEnds.swing(ai, c -> c.isCreature() && c.canBeDestroyed() && Trade.value(c) > 100) >= TaughtCards.WORTH_A_SWEEP ? 3 : 1;
        default:
            return 1;
        }
    }

    private static int bestCreature(final Iterable<Card> cards) {
        int best = 0;
        for (final Card c : cards) {
            best = c.isCreature() ? Math.max(best, Trade.value(c)) : best;
        }
        return best;
    }
}
