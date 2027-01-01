package forge.ai;

import forge.ai.simulation.LegalityGuard;
import forge.game.card.CardUtil;
import forge.game.combat.Combat;
import forge.game.phase.PhaseType;
import forge.game.phase.PhaseHandler;
import forge.game.ability.AbilityUtils;
import forge.ai.ability.TokenAi;
import forge.game.cost.CostDiscard;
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
        if (sa == null) {
            return null;
        }
        if (sa.isSpell() && buysTokens(sa)) {
            return fodderForTokens(ai, sa, candidates);
        }
        if (LooseEnds.isUpgrade(sa)) {
            return LooseEnds.upgradeFrom(ai, sa, candidates);
        }
        if (drawsByPower(sa)) {
            return forCards(ai, sa, candidates, sa.isSpell() ? 50 : 0);
        }
        if (!sa.isSpell()) {
            return buysTokens(sa) ? fodderForTokens(ai, sa, candidates) : spareToken(ai, sa, candidates);
        }
        if (countsSacrificedPower(sa, "NumDmg")) {
            final Card ammo = flung(ai, sa);
            return ammo != null && candidates.contains(ammo) ? ammo : null;
        }
        final int most = Math.max(Math.max(SMALL, Math.max(LastCards.extraPrice(sa), Math.max(LooseEnds.extraPrice(sa), OddJobs.extraPrice(ai, sa)))), sa.usesTargeting() && LegalityGuard.isHostile(sa) ? bestTarget(ai, sa) - 60
                : sa.getHostCard().isCreature() ? ComputerUtilCard.evaluateCreature(sa.getHostCard()) - 120 : 0); // Vile Mutilator
        final CardCollection small = CardLists.filter(candidates, c -> !c.isLand() && !c.isCommander() && c != sa.getHostCard()
                && (value(c) <= most || comesBack(c)));
        return small.stream().min(Comparator.comparingInt((Card c) -> comesBack(c) ? 0 : value(c))
                .thenComparingInt(Card::getId)).orElse(null);
    }

    /** Disciple of Bolas, Life's Legacy, Momentous Fall: as many cards as the creature given up has power. */
    static boolean drawsByPower(final SpellAbility sa) {
        for (SpellAbility part = sa; part != null; part = part.getSubAbility()) {
            if (part.getApi() == ApiType.Draw && part.getSVar(part.getParamOrDefault("NumCards", "1")).matches("(Sacrificed|RememberedLKI)\\$CardPower")) {
                return true;
            }
        }
        return false;
    }

    /** The one of them that leaves the AI with the most, or null when none is worth it. */
    static Card forCards(final Player ai, final SpellAbility sa, final Iterable<Card> candidates, final int least) {
        final int room = ai.getMaxHandSize() - ai.getCardsIn(ZoneType.Hand).size() + 2;
        final CardCollection lost = doomed(ai, sa, candidates);
        Card best = null;
        int most = least;
        for (final Card c : candidates) {
            if (c.isCommander() || c == sa.getHostCard() || !c.isCreature() || c.getNetPower() < 2 || ai.getCardsIn(ZoneType.Library).size() < c.getNetPower() + 3) {
                continue;
            }
            final int gain = 55 * Math.min(room, c.getNetPower()) - price(c, lost);
            if (gain > most) {
                most = gain;
                best = c;
            }
        }
        return best;
    }

    /** What the best permanent is worth that this spell takes from the opponent: the one it is aimed at, or may be. */
    private static int bestTarget(final Player ai, final SpellAbility sa) {
        int best = 0;
        for (final Card c : sa.getTargets().isEmpty() ? CardUtil.getValidCardsToTarget(sa) : sa.getTargets().getTargetCards()) {
            if (c.getController().isOpponentOf(ai)) {
                best = Math.max(best, value(c));
            }
        }
        return best;
    }

    /**
     * Peregrin Took, Sai, Witch's Oven, Fountainport: an ability that asks for a sacrifice could be used again and again, so
     * it gets one token a turn that is worth less than what it buys: a Food, a Clue, a Treasure when there is other mana
     * enough, or after the attack a 1/1 for a card or better.
     */
    private static Card spareToken(final Player ai, final SpellAbility sa, final CardCollection candidates) {
        if (!sa.isActivatedAbility() || sa.isManaAbility()) {
            return null;
        }
        final CardCollection lost = doomed(ai, sa, candidates);
        if (!lost.isEmpty()) {
            return lost.getLast();
        }
        if (sa.getActivationsThisTurn() > 0) {
            return null;
        }
        final CardCollection tokens = CardLists.filter(candidates, c -> c.isToken() && !c.isLand() && c != sa.getHostCard()
                && !sa.getTargets().contains(c));
        final int mana = CardLists.count(ai.getCardsIn(ZoneType.Battlefield), c -> !c.isToken() && !c.getManaAbilities().isEmpty());
        final Card trinket = tokens.stream().filter(c -> c.isArtifact() && !c.isCreature() && !c.isEquipment() && c.getCMC() == 0
                && (mana >= 4 || !c.getName().equals("Treasure")))
                .min(Comparator.comparingInt((Card c) -> c.getName().equals("Treasure") ? 1 : 0).thenComparingInt(Card::getId)).orElse(null);
        if (trinket != null) {
            return trinket;
        }
        final PhaseHandler ph = ai.getGame().getPhaseHandler();
        if (!buysACard(sa) || !(ph.is(PhaseType.MAIN2, ai) || (ph.is(PhaseType.END_OF_TURN) && ai.equals(ph.getNextTurn())))) {
            return null;
        }
        return tokens.stream().filter(c -> c.isCreature() && c.getNetPower() <= 1 && c.getNetToughness() <= 1 && !c.isEquipped()
                && !c.isEnchanted()).min(Comparator.comparingInt((Card c) -> value(c)).thenComparingInt(Card::getId)).orElse(null);
    }

    /**
     * The creatures that a removal spell or this combat takes from the AI anyway, best first: giving them up costs nothing.
     * Not a blocker that kills what it blocks, or one that keeps the damage of a trampling attacker away.
     */
    static CardCollection doomed(final Player ai, final SpellAbility sa, final Iterable<Card> candidates) {
        final PhaseHandler ph = ai.getGame().getPhaseHandler();
        final Combat combat = ai.getGame().getCombat();
        final boolean blocked = combat != null && ph.is(PhaseType.COMBAT_DECLARE_BLOCKERS);
        if (!blocked && ai.getGame().getStack().isEmpty()) {
            return new CardCollection();
        }
        return CardLists.filter(Threatened.among(ai, null, candidates), c -> c.isCreature() && c != sa.getHostCard()
                && !sa.getTargets().contains(c) && (!blocked || (!ComputerUtilCombat.willOpposingCreatureDieInCombat(ai, c, combat)
                && !ComputerUtilCombat.isDangerousToSacInCombat(ai, c, combat))));
    }

    /** Ghoulcaller Gisa, Magda, Legion Extruder: "sacrifice a creature, three Treasures, another artifact: create tokens". */
    static boolean buysTokens(final SpellAbility sa) {
        final CostSacrifice cost = sa.getApi() == ApiType.Token && (sa.isActivatedAbility() || sa.isSpell() && countsSacrificedPower(sa, "TokenAmount")) && !sa.isPwAbility() && !sa.usesTargeting()
                ? sa.getPayCosts().getCostPartByType(CostSacrifice.class) : null;
        return cost != null && !cost.payCostFromSource() && cost.getAmount().matches("[1-9]") && sa.hasParam("TokenScript")
                && !sa.getParam("TokenScript").contains(",") && !sa.hasParam("TokenPower")
                && (sa.getParamOrDefault("TokenAmount", "1").matches("[1-9]") || countsSacrificedPower(sa, "TokenAmount"));
    }

    /** The one of them that leaves the AI with the most once it has become tokens. */
    private static Card fodderForTokens(final Player ai, final SpellAbility sa, final CardCollection candidates) {
        final CardCollection lost = doomed(ai, sa, candidates);
        Card best = null;
        int most = Integer.MIN_VALUE;
        for (final Card c : candidates) {
            if (c.isLand() || c.isCommander() || c == sa.getHostCard() || c.isEquipped()) {
                continue;
            }
            final int gain = tokensFor(ai, sa, c) - price(c, lost);
            if (gain > most) {
                best = c;
                most = gain;
            }
        }
        return best;
    }

    private static int price(final Card c, final CardCollection lost) {
        return lost.contains(c) ? 0 : comesBack(c) ? 20 : value(c);
    }

    private static int tokensFor(final Player ai, final SpellAbility sa, final Card given) {
        final Card token = TokenAi.spawnToken(ai, sa);
        if (token == null || (token.isCreature() && token.getNetToughness() < 1)) {
            return 0;
        }
        final String amount = sa.getParamOrDefault("TokenAmount", "1");
        final int many = amount.matches("[1-9]") ? Integer.parseInt(amount) : Math.max(0, given.getNetPower());
        return many * (token.isCreature() ? ComputerUtilCard.evaluateCreature(token) - 20 : 40);
    }

    /** Whether it is the time for that, and the tokens are worth more than what they cost. */
    static boolean goodForTokens(final Player ai, final SpellAbility sa) {
        final CostSacrifice cost = sa.getPayCosts().getCostPartByType(CostSacrifice.class);
        final CardCollection left = CardLists.filter(CardLists.getValidCards(ai.getCardsIn(ZoneType.Battlefield), cost.getType().split(";"),
                ai, sa.getHostCard(), sa), c -> c.canBeSacrificedBy(sa, false));
        final CardCollection lost = doomed(ai, sa, left);
        final int count = Integer.parseInt(cost.getAmount());
        int gain = 0;
        boolean now = false;
        for (int i = 0; i < count; i++) {
            final Card given = fodderForTokens(ai, sa, left);
            if (given == null) {
                return false;
            }
            gain += i == 0 ? tokensFor(ai, sa, given) - price(given, lost) : -price(given, lost);
            now |= lost.contains(given);
            left.remove(given);
        }
        final int mana = sa.getPayCosts().getTotalMana() == null ? 0 : sa.getPayCosts().getTotalMana().getCMC();
        if (gain < 30 + 10 * mana) {
            return false;
        }
        final PhaseHandler ph = ai.getGame().getPhaseHandler();
        final Card token = TokenAi.spawnToken(ai, sa);
        final boolean time = ai.getGame().getStack().isEmpty() && (ph.is(PhaseType.MAIN2, ai)
                || (ph.is(PhaseType.MAIN1, ai) && token.hasKeyword(Keyword.HASTE))
                || (ph.is(PhaseType.END_OF_TURN) && ai.equals(ph.getNextTurn())));
        return now || (time && TaughtCards.manaIsSpare(ai, sa, mana));
    }

    /** What the ability does is worth a 1/1. */
    private static boolean buysACard(final SpellAbility sa) {
        for (SpellAbility part = sa; part != null; part = part.getSubAbility()) {
            switch (part.getApi() == null ? ApiType.Cleanup : part.getApi()) {
            case Draw: case Dig: case Destroy: case ChangeZone: case GainControl: case MakeCard: case Sacrifice:
                return true;
            case DealDamage:
                return part.getTargets().stream().anyMatch(Card.class::isInstance);
            case Token:
                return true;
            default:
                break;
            }
        }
        return false;
    }

    /** Twitching Doll: the tokens it leaves behind are worth more than it is. */
    private static boolean leavesMore(final Player ai, final Card source, final SpellAbility sa) {
        if (sa == null || !sa.isActivatedAbility() || sa.getApi() != ApiType.Token || !sa.hasParam("TokenScript") || source.isCommander()) {
            return false;
        }
        final int amount = AbilityUtils.calculateAmount(source, sa.getParamOrDefault("TokenAmount", "1"), sa);
        final Card token = amount < 2 ? null : TokenAi.spawnToken(ai, sa);
        return token != null && token.isCreature() && token.getNetToughness() > 0
                && amount * (ComputerUtilCard.evaluateCreature(token) - 20) > value(source) + 60;
    }

    /**
     * Mind Stone, the Lockets: a mana source that can be sacrificed for a card. The AI did so at the first chance, often in
     * the turn it was cast. It is worth its card once the AI has all the mana it can use without it.
     */
    static boolean givesUpManaSource(final Player ai, final SpellAbility sa) {
        final Card source = sa.getHostCard();
        if (!(sa.getApi() == ApiType.Draw || sa.getApi() == ApiType.Dig) || !sa.isActivatedAbility() || source.isLand()
                || source.isToken() || source.getManaAbilities().isEmpty() || !ComputerUtilCost.isSacrificeSelfCost(sa.getPayCosts())) {
            return false;
        }
        final int others = CardLists.count(ai.getCardsIn(ZoneType.Battlefield), c -> c != source && !c.isToken() && !c.getManaAbilities().isEmpty());
        int wanted = 4;
        for (final Card c : ai.getCardsIn(ZoneType.Hand)) {
            wanted = Math.max(wanted, c.isLand() ? 0 : c.getCMC());
        }
        for (final Card c : ai.getCommanders()) {
            if (c.isInZone(ZoneType.Command)) {
                wanted = Math.max(wanted, c.getCMC() + 2 * ai.getCommanderCast(c));
            }
        }
        // two spells a turn are better than one
        wanted = Math.min(8, ai.getCardsIn(ZoneType.Hand).size() > 1 ? Math.max(6, wanted) : wanted);
        return others < wanted;
    }

    /** An ability of a card in the hand that is paid for by discarding that card, other than cycling. */
    static boolean isChannel(final SpellAbility sa) {
        final CostDiscard cost = sa.isActivatedAbility() && !sa.isCycling() ? sa.getPayCosts().getCostPartByType(CostDiscard.class) : null;
        return cost != null && cost.payCostFromSource() && sa.getRestrictions().getZone() == ZoneType.Hand;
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
        if (leavesMore(ai, source, sa)) {
            return true;
        }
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
