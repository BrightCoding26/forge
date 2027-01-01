package forge.ai;

import forge.card.ColorSet;
import forge.game.ability.ApiType;
import forge.game.card.Card;
import forge.game.card.CardCollection;
import forge.game.card.CardCollectionView;
import forge.game.card.CardLists;
import forge.game.card.CardPredicates;
import forge.game.keyword.Keyword;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.zone.ZoneType;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Which card in hand the AI can spare best. It used to give up the cheapest artifact or enchantment whatever it does, the
 * first land of the hand whatever its colours, and below that the most expensive card it can't pay for next turn, a removal
 * spell or a bomb as readily as anything else. Here every card gets a price: what it does once it is cast, less for every turn
 * that it is still out of reach, and a land counts as long as the hand needs more of them.
 */
final class Discards {
    private static final List<Keyword> USEFUL_IN_THE_GRAVEYARD = List.of(Keyword.FLASHBACK, Keyword.ESCAPE, Keyword.DISTURB, Keyword.EMBALM,
            Keyword.ETERNALIZE, Keyword.UNEARTH, Keyword.ENCORE, Keyword.RETRACE, Keyword.JUMP_START, Keyword.SCAVENGE, Keyword.DREDGE);
    private static final List<Keyword> CHEAPER_THAN_IT_LOOKS = List.of(Keyword.AFFINITY, Keyword.DELVE, Keyword.CONVOKE, Keyword.IMPROVISE,
            Keyword.CYCLING, Keyword.TYPECYCLING, Keyword.FORETELL, Keyword.EVOKE, Keyword.SUSPEND, Keyword.WARP, Keyword.PLOT);

    private Discards() {
    }

    /** The one to give up, or null when there is nothing to choose from. {@code gone}: chosen already, still in the hand. */
    static Card worst(final Player ai, final CardCollectionView candidates, final CardCollectionView gone) {
        final CardCollection hand = new CardCollection(ai.getCardsIn(ZoneType.Hand));
        hand.removeAll(gone);
        final int landsInPlay = CardLists.count(ai.getCardsIn(ZoneType.Battlefield), CardPredicates.LANDS_PRODUCING_MANA);
        final CardCollection lands = CardLists.filter(hand, CardPredicates.LANDS);
        int dearest = 4;
        for (final Card c : hand) {
            if (!c.isLand()) {
                dearest = Math.max(dearest, Math.min(7, c.getCMC()));
            }
        }
        for (final Card c : ai.getCardsIn(ZoneType.Command)) {
            if (c.isCommander()) {
                dearest = Math.max(dearest, Math.min(7, c.getCMC()));
            }
        }
        final boolean spareLand = landsInPlay + lands.size() > dearest;
        final int mana = ComputerUtilMana.getAvailableManaEstimate(ai, false) + (lands.isEmpty() ? 0 : 1);
        final byte colors = colors(ai, lands);
        final CardCollection spares = CardLists.filter(new CardCollection(candidates), CardPredicates.LANDS);
        final Card landToSpare = spares.isEmpty() ? null : spareLand(ai, spares, lands, landsInPlay);
        Card worst = null;
        int least = Integer.MAX_VALUE;
        final StringBuilder prices = new StringBuilder();
        for (final Card c : candidates) {
            if (c.isLand() && c != landToSpare) {
                continue;
            }
            int keep = c.isLand() ? spareLand ? 30 : landsInPlay + lands.size() <= 4 ? 600 : 220 : price(ai, c, mana, colors);
            if (c.hasSVar("DoNotDiscardIfAble")) {
                keep += 1000;
            }
            prices.append(" | ").append(c.getName()).append(' ').append(keep);
            if (keep < least) {
                least = keep;
                worst = c;
            }
        }
        if (Integer.getInteger("forge.debugCastAi", 0) > 0) {
            System.out.println("CastAiDebug: " + ai + " can spare " + worst + " of" + prices + " with " + mana + " mana");
        }
        return worst;
    }

    /** The land that is missed least: no colour of it is missed, and it does nothing else. */
    private static Card spareLand(final Player ai, final CardCollectionView candidates, final CardCollectionView lands, final int inPlay) {
        Card worst = null;
        int least = Integer.MAX_VALUE;
        for (final Card c : candidates) {
            final CardCollection others = new CardCollection(lands);
            others.remove(c);
            int keep = 40 * (Integer.bitCount(colors(ai, lands)) - Integer.bitCount(colors(ai, others))) + (c.isBasicLand() ? 0 : 10);
            for (final SpellAbility sa : c.getNonManaAbilities()) {
                keep += sa.isActivatedAbility() ? 10 : 0;
            }
            if (c.hasKeyword(Keyword.CYCLING) || c.hasKeyword(Keyword.TYPECYCLING)) {
                keep += 15;
            }
            if (keep < least) {
                least = keep;
                worst = c;
            }
        }
        return worst;
    }

    /** The colours of mana that its permanents make, tapped or not, and those of these lands. */
    private static byte colors(final Player ai, final Iterable<Card> lands) {
        final CardCollection sources = new CardCollection(ai.getCardsIn(ZoneType.Battlefield));
        sources.addAll(lands);
        final Set<String> names = new HashSet<>();
        for (final Card c : sources) {
            names.addAll(c.getProducibleColors());
        }
        return ColorSet.fromNames(names).getColor();
    }

    private static int price(final Player ai, final Card c, final int mana, final byte colors) {
        int keep;
        if (c.isCreature()) {
            keep = ComputerUtilCard.evaluateCreature(c);
        } else if (c.isPlaneswalker()) {
            keep = 200 + 20 * Math.min(6, c.getCMC());
        } else {
            keep = 105 + 22 * Math.min(7, c.getCMC()) + whatItDoes(ai, c);
        }
        final int missing = c.getCMC() - mana;
        if (missing > 0 && !isCheaperThanItLooks(c)) {
            keep -= 35 * missing;
        }
        if (!c.getColor().hasNoColorsExcept(colors)) {
            keep -= 40;
        }
        if (USEFUL_IN_THE_GRAVEYARD.stream().anyMatch(c::hasKeyword)) {
            keep -= 80; // it isn't lost
        }
        if (c.getType().isLegendary() && ai.isCardInPlay(c.getName())) {
            keep -= 100;
        }
        return keep;
    }

    private static boolean isCheaperThanItLooks(final Card c) {
        return c.isAdventureCard() || c.isSplitCard() || c.isModal() || CHEAPER_THAN_IT_LOOKS.stream().anyMatch(c::hasKeyword);
    }

    private static int whatItDoes(final Player ai, final Card c) {
        if (c.isAura() || c.isEquipment()) {
            return ai.getCreaturesInPlay().isEmpty() ? -50 : -15;
        }
        final SpellAbility sa = c.getFirstSpellAbility();
        if (sa == null) {
            return 0;
        }
        final ApiType api = sa.getApi();
        if (api == ApiType.Destroy || api == ApiType.DealDamage || api == ApiType.DestroyAll || api == ApiType.DamageAll || api == ApiType.GainControl
                || api == ApiType.SacrificeAll || api == ApiType.Sacrifice && !sa.getParamOrDefault("Defined", "").isEmpty()
                || (api == ApiType.Pump || api == ApiType.PumpAll) && sa.isCurse()
                || api == ApiType.ChangeZone && "Battlefield".equals(sa.getParam("Origin")) && "Exile".equals(sa.getParam("Destination"))) {
            return ai.getOpponents().getCreaturesInPlay().isEmpty() ? 50 : 80;
        }
        if (api == ApiType.Counter || api == ApiType.Draw || api == ApiType.Dig || api == ApiType.Charm) {
            return 40;
        }
        if (!c.getManaAbilities().isEmpty()) {
            return CardLists.count(ai.getCardsIn(ZoneType.Battlefield), CardPredicates.LANDS_PRODUCING_MANA) >= 6 ? -50 : 10;
        }
        return 0;
    }
}
