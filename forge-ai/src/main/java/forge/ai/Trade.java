package forge.ai;

import forge.ai.ability.Threatened;
import forge.game.cost.CostSacrifice;
import forge.game.ability.ApiType;
import forge.game.card.Card;
import forge.game.card.CardCollection;
import forge.game.card.CardLists;
import forge.game.keyword.Keyword;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.zone.ZoneType;

import java.util.Comparator;

/**
 * What the AI gives up as a cost, and for what.
 *
 * Whether a spell may be paid for with "sacrifice a creature" depended on a switch in the AI's profile that is off in
 * the one these games are played with, so Village Rites, Deadly Dispute and every other such spell waited for a card
 * marked as fodder and was hardly ever cast. And a creature that says "sacrifice this: destroy target artifact" or
 * "counter target spell" was only given up when it was dying anyway.
 */
final class Trade {
    /** A creature worth more than this, in units of ComputerUtilCard.evaluateCreature, is not given up for a card. */
    private static final int SMALL = 150;

    private Trade() {
    }

    /** What it costs the AI to lose this permanent. */
    static int value(final Card c) {
        if (c.isCreature()) {
            return ComputerUtilCard.evaluateCreature(c) - (c.isToken() ? 20 : 0);
        }
        if (c.isToken()) {
            return 40; // Treasure, Food, Clue, Blood
        }
        return 70 + 40 * c.getCMC() + (c.getManaAbilities().isEmpty() ? 0 : 60);
    }

    /** The cheapest of {@code candidates} to sacrifice for a spell, or null when all are worth keeping. No lands. */
    static Card fodder(final Player ai, final SpellAbility sa, final CardCollection candidates) {
        if (sa == null || !sa.isSpell()) {
            return null; // an ability could ask for one after another
        }
        if (countsSacrificedPower(sa, "NumDmg")) {
            final Card ammo = flung(ai, sa);
            return ammo != null && candidates.contains(ammo) ? ammo : null;
        }
        final CardCollection small = CardLists.filter(candidates, c -> !c.isLand() && !c.isCommander() && c != sa.getHostCard()
                && (value(c) <= SMALL || comesBack(c)));
        return small.stream().min(Comparator.comparingInt((Card c) -> comesBack(c) ? 0 : value(c))
                .thenComparingInt(Card::getId)).orElse(null);
    }

    /** The amount in this parameter is the power of the creature sacrificed for the spell. */
    static boolean countsSacrificedPower(final SpellAbility sa, final String param) {
        return sa.hasParam(param) && "Sacrificed$CardPower".equals(sa.getSVar(sa.getParam(param)))
                && sa.getPayCosts().getCostPartByType(CostSacrifice.class) != null;
    }

    /** The creature to throw: the smallest that finishes an opponent, else the strongest that is dying anyway. */
    static Card flung(final Player ai, final SpellAbility sa) {
        final CardCollection own = CardLists.filter(ai.getCreaturesInPlay(), c -> c.canBeSacrificedBy(sa, false) && c.getNetPower() > 0);
        CardLists.sortByPowerDesc(own);
        Card finisher = null;
        for (final Card c : own) {
            if (ai.getOpponents().stream().anyMatch(p -> sa.canTarget(p)
                    && ComputerUtilCombat.predictDamageTo(p, c.getNetPower(), sa.getHostCard(), false) >= p.getLife())) {
                finisher = c;
            }
        }
        if (finisher != null) {
            return finisher;
        }
        final CardCollection dying = sa.getHostCard().isInstant() ? Threatened.among(ai, null, own) : new CardCollection();
        CardLists.sortByPowerDesc(dying);
        return dying.isEmpty() ? null : dying.get(0);
    }

    private static boolean comesBack(final Card c) {
        return c.isCreature() && !c.isToken() && ComputerUtilCard.hasActiveUndyingOrPersist(c);
    }

    /** "Sacrifice this creature: destroy target artifact", "counter target spell": what it hits is worth more than it is. */
    static boolean worthItself(final Player ai, final Card source, final SpellAbility sa) {
        if (sa == null || !sa.isActivatedAbility() || !sa.usesTargeting() || source.isCommander()) {
            return false;
        }
        final int own = value(source);
        if (sa.getApi() == ApiType.Counter) {
            final SpellAbility spell = sa.getTargets().getFirstTargetedSpell();
            return spell != null && spell.isSpell() && spell.getActivatingPlayer().isOpponentOf(ai)
                    && 70 + 40 * spell.getHostCard().getCMC() > own;
        }
        if (sa.getApi() != ApiType.Destroy && !(sa.getApi() == ApiType.ChangeZone && "Battlefield".equals(sa.getParam("Origin")))) {
            return false;
        }
        int gain = 0;
        for (final Card hit : sa.getTargets().getTargetCards()) {
            if (!hit.isInZone(ZoneType.Battlefield) || !hit.getController().isOpponentOf(ai)
                    || (sa.getApi() == ApiType.Destroy && hit.hasKeyword(Keyword.INDESTRUCTIBLE))) {
                return false;
            }
            gain += hit.isLand() ? 0 : value(hit);
        }
        return gain > own;
    }
}
