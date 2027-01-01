package forge.ai;

import forge.ai.simulation.LegalityGuard;
import forge.game.ability.AbilityUtils;
import forge.game.ability.ApiType;
import forge.game.card.Card;
import forge.game.card.CardCollection;
import forge.game.card.CardCollectionView;
import forge.game.card.CardLists;
import forge.game.card.CardPredicates;
import forge.game.card.CardUtil;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.trigger.Trigger;
import forge.game.zone.ZoneType;

/**
 * What a search for any card takes (Demonic Tutor, Grim Tutor, Enlightened Tutor, Micromancer). Forge takes the best creature
 * it can cast soon, whatever the board looks like. Here every card is worth what it would do now: the removal what it removes,
 * the sweeper what it sweeps more of theirs than of the AI's, the creature itself; and less when it can't be cast next turn.
 */
final class Tutors {
    private Tutors() {
    }

    /** The card to take, or null to leave it to Forge: one kind of card only, or a land is what is missing. */
    static Card pick(final Player ai, final SpellAbility search, final CardCollection found) {
        final CardCollection cards = CardLists.filter(found, c -> !c.isLand() && !c.getName().equals(search.getHostCard().getName()));
        final CardCollectionView hand = ai.getCardsIn(ZoneType.Hand);
        final boolean landInHand = hand.anyMatch(CardPredicates.LANDS);
        if (cards.isEmpty() || cards.allMatch(CardPredicates.CREATURES) || !landInHand && ai.getLandsInPlay().size() < 4) {
            return null;
        }
        final int soon = ComputerUtilMana.getAvailableManaEstimate(ai, false) + (landInHand ? 1 : 0);
        final boolean danger = ComputerUtil.aiLifeInDanger(ai, false, 0);
        Card best = null;
        int most = 0;
        for (final Card c : cards) {
            final int worth = worth(ai, c, hand, soon, danger);
            if (worth > most || worth == most && best != null && c.getName().compareTo(best.getName()) < 0) {
                most = worth;
                best = c;
            }
        }
        if (AiController.DEBUG_CAST_AI && best != null) {
            System.out.println("CastAiDebug: " + ai.getName() + " searches with " + search.getHostCard().getName() + ", mana " + soon + ": takes "
                    + best.getName() + " (" + most + ")");
        }
        return best;
    }

    private static int worth(final Player ai, final Card c, final CardCollectionView hand, final int soon, final boolean danger) {
        final SpellAbility sa = c.getFirstSpellAbility();
        if (sa == null || hand.anyMatch(CardPredicates.nameEquals(c.getName())) || c.getType().isLegendary() && ai.isCardInPlay(c.getName())) {
            return 0;
        }
        sa.setActivatingPlayer(ai);
        final int late = Math.max(0, c.getCMC() - soon);
        if (danger && late > 0) {
            return 0;
        }
        int worth = 0;
        if (c.isCreature()) {
            worth = ComputerUtilCard.evaluateCreature(c);
        } else if (c.isPlaneswalker()) {
            worth = 200 + 10 * c.getCMC() - (danger ? 100 : 0);
        } else if (c.isPermanent()) {
            worth = !c.getManaAbilities().isEmpty() ? soon < 5 ? 170 : 60 : 110 + 15 * c.getCMC() - (danger ? 80 : 0);
        } else {
            worth = spell(ai, sa, hand);
        }
        if (c.isPermanent()) {
            int enters = 0;
            for (final Trigger t : c.getTriggers()) {
                if ("Battlefield".equals(t.getParam("Destination")) && t.getParamOrDefault("ValidCard", "").contains("Self")) {
                    final SpellAbility does = t.ensureAbility();
                    if (does != null) {
                        does.setActivatingPlayer(ai);
                        enters = Math.max(enters, c.isCreature() ? removes(ai, does) * 2 / 3 : removes(ai, does));
                    }
                }
            }
            worth = c.isCreature() ? worth + enters : Math.max(worth, enters);
        }
        return worth - 60 * late;
    }

    private static int spell(final Player ai, final SpellAbility sa, final CardCollectionView hand) {
        int worth = 0;
        for (SpellAbility part = sa; part != null; part = part.getSubAbility()) {
            part.setActivatingPlayer(ai);
            worth = Math.max(worth, Math.max(sweeps(ai, part), removes(ai, part)));
            if (part.getApi() == ApiType.Draw && !"Opponent".equals(part.getParam("Defined"))) {
                final String n = part.getParamOrDefault("NumCards", "1");
                worth = Math.max(worth, 40 + 70 * (n.matches("\\d") ? Integer.parseInt(n) : 2));
            } else if (part.getApi() == ApiType.Counter) {
                worth = Math.max(worth, 150);
            } else if (part.getApi() == ApiType.Token) {
                worth = Math.max(worth, 100 + 15 * sa.getHostCard().getCMC());
            }
        }
        // one answer more than there are questions
        if (worth > 0 && hand.anyMatch(h -> !h.isLand() && !h.isPermanent() && h.getFirstSpellAbility() != null && h.getFirstSpellAbility().getApi() == sa.getApi())) {
            worth = worth * 2 / 3;
        }
        return Math.max(worth, 60);
    }

    /** What their best permanent is worth that this may take away. */
    private static int removes(final Player ai, final SpellAbility sa) {
        if (!sa.usesTargeting() || sa.getApi() == ApiType.Counter || sa.getApi() == ApiType.Tap || !LegalityGuard.isHostile(sa)) {
            return 0;
        }
        final Card host = sa.getHostCard();
        final int damage = sa.getApi() == ApiType.DealDamage ? sa.costHasManaX() ? 4 : AbilityUtils.calculateAmount(host, sa.getParamOrDefault("NumDmg", "0"), sa) : 0;
        int best = 0;
        for (final Card c : CardUtil.getValidCardsToTarget(sa)) {
            if (c.getController().isOpponentOf(ai) && (sa.getApi() != ApiType.DealDamage || c.isCreature() && LooseEnds.dies(c, damage, host))) {
                best = Math.max(best, Trade.value(c));
            }
        }
        // back in its owner's hand it is only late
        return "Hand".equals(sa.getParam("Destination")) ? best / 2 : best == 0 ? 0 : best + 30;
    }

    /** What a sweeper takes of theirs, less what it takes of the AI's. */
    private static int sweeps(final Player ai, final SpellAbility sa) {
        final ApiType api = sa.getApi();
        final String valid = sa.getParamOrDefault(api == ApiType.ChangeZoneAll ? "ChangeType" : "ValidCards", "");
        if (api != ApiType.DestroyAll && api != ApiType.DamageAll && !(api == ApiType.ChangeZoneAll && "Battlefield".equals(sa.getParam("Origin")))
                || valid.isEmpty()) {
            return 0;
        }
        final Card host = sa.getHostCard();
        final int damage = api == ApiType.DamageAll ? sa.costHasManaX() ? 3 : AbilityUtils.calculateAmount(host, sa.getParamOrDefault("NumDmg", "0"), sa) : 0;
        int gain = 0;
        for (final Card c : CardLists.getValidCards(ai.getGame().getCardsIn(ZoneType.Battlefield), valid, ai, host, sa)) {
            if (c.isLand() || api == ApiType.DamageAll && (!c.isCreature() || !LooseEnds.dies(c, damage, host))
                    || api == ApiType.DestroyAll && c.hasKeyword(forge.game.keyword.Keyword.INDESTRUCTIBLE)) {
                continue;
            }
            gain += c.getController().isOpponentOf(ai) ? Trade.value(c) : -Trade.value(c);
        }
        return "Hand".equals(sa.getParam("Destination")) ? gain / 2 : gain * 4 / 5;
    }
}
