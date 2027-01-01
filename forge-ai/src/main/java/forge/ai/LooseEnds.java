package forge.ai;

import static forge.ai.TaughtCards.no;
import static forge.ai.TaughtCards.ownMain;
import static forge.ai.TaughtCards.yes;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

import forge.game.ability.AbilityUtils;
import forge.game.ability.ApiType;
import forge.game.card.Card;
import forge.game.card.CardCollection;
import forge.game.card.CardLists;
import forge.game.card.CardUtil;
import forge.game.combat.Combat;
import forge.game.cost.CostSacrifice;
import forge.game.keyword.Keyword;
import forge.game.phase.PhaseHandler;
import forge.game.phase.PhaseType;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.zone.ZoneType;

/**
 * Spells of a shape that no AI class knows: damage dealt by one creature to another, a part with "up to", an amount that is
 * only known once the spell is paid for, land destruction, a new hand for everyone. Found with the card lab among the cards
 * that few decks play. Null means "no opinion", and nothing here may draw from the RNG.
 */
public final class LooseEnds {
    /** A 2/2 for two mana is at about 135: what is worth less is not worth a card. */
    private static final int WORTH_A_CARD = 130;

    private LooseEnds() {
    }

    static AiAbilityDecision spell(final Player ai, final SpellAbility sa) {
        final AiAbilityDecision known = withKnownAmount(ai, sa);
        if (known != null) {
            return known;
        }
        if (isCantripOnACreature(sa)) {
            return cantripOnACreature(ai, sa);
        }
        if (isPlainCantrip(sa)) {
            return spareMoment(ai, sa) ? yes() : no(AiPlayDecision.AnotherTime);
        }
        if (sa.getApi() == ApiType.Destroy && sa.getParamOrDefault("ValidTgts", "").equals("Artifact,Land")) {
            return artifactOrLand(ai, sa);
        }
        if (sa.getApi() == ApiType.DamageAll && sa.getHostCard().hasKeyword(Keyword.CASCADE)) {
            return quiet(ai) && ownMain(ai) ? yes() : no(AiPlayDecision.AnotherTime); // the free spells are most of it
        }
        if (sa.getApi() == ApiType.Draw && Trade.drawsByPower(sa) && sa.getPayCosts().hasSpecificCostType(CostSacrifice.class)) {
            return sacrificeForCards(ai, sa);
        }
        if (isUpgrade(sa)) {
            return quiet(ai) && ai.getGame().getPhaseHandler().is(PhaseType.MAIN2, ai) && upgradeFrom(ai, sa, sacrifices(ai, sa)) != null
                    ? yes() : no(AiPlayDecision.MissingNeededCards);
        }
        return byName(ai, sa);
    }

    private static AiAbilityDecision byName(final Player ai, final SpellAbility sa) {
        switch (sa.getHostCard().getName()) {
        case "Reckless Rage":
            return recklessRage(ai, sa);
        case "Self-Destruct":
            return selfDestruct(ai, sa);
        case "Coordinated Clobbering":
            return coordinatedClobbering(ai, sa);
        case "Mutiny": case "Breaking of the Fellowship":
            return mutiny(ai, sa);
        case "Signature Slam":
            return signatureSlam(ai, sa);
        case "Sylvan Smite":
            return bite(ai, sa, sa.getSubAbility(), sa.metConditions() ? 1 : 0);
        case "Cut Propulsion":
            return removal(ai, sa, c -> dies(c, c.getNetPower() * (c.hasKeyword(Keyword.FLYING) ? 2 : 1), c));
        case "Rending Flame":
            return removal(ai, sa, c -> c.isPlaneswalker() ? c.getCurrentLoyalty() <= 5 : dies(c, 5, sa.getHostCard()));
        case "Dissection Practice":
            return dissectionPractice(ai, sa);
        case "Faerie Fencing":
            return faerieFencing(ai, sa);
        case "Meteor Swarm":
            return divide(ai, sa, 8, ComputerUtilCost.setMaxXValue(sa, ai, false));
        case "Fire Covenant":
            return divide(ai, sa, ai.getLife() - Math.max(8, ai.getStartingLife() / 3), 99);
        case "Stolen by the Fae":
            return stolenByTheFae(ai, sa);
        case "Better Offer":
            return betterOffer(ai, sa);
        case "Ascend from Avernus":
            return ascendFromAvernus(ai, sa);
        case "Divergent Equation":
            return divergentEquation(ai, sa);
        case "Reconstruct History":
            return reconstructHistory(ai, sa);
        case "Eldritch Pact":
            return eldritchPact(ai, sa);
        case "Clone Legion":
            return cloneLegion(ai, sa);
        case "Reckoner's Bargain": case "Treacherous Greed":
            return sacrificeForCards(ai, sa);
        case "Soul Immolation":
            return soulImmolation(ai, sa);
        case "Subterranean Tremors":
            return subterraneanTremors(ai, sa);
        case "Summary Dismissal": case "Glen Elendra's Answer":
            return answerAll(ai);
        case "Comeuppance":
            return comeuppance(ai);
        case "Day's Undoing": case "Echo of Eons": case "Archival Whorl":
            return newHands(ai, sa);
        case "Spirit Water Revival":
            return ai.getGame().getPhaseHandler().is(PhaseType.MAIN2, ai) && quiet(ai) && ai.getCardsIn(ZoneType.Library).size() > 8
                    ? yes() : no(AiPlayDecision.WaitForMain2);
        case "Armageddon": case "Ravages of War":
            return armageddon(ai);
        case "Shake the Foundations":
            return shakeTheFoundations(ai, sa);
        case "First Day of Class":
            return firstDayOfClass(ai, sa);
        case "Retraction Helix":
            return retractionHelix(ai, sa);
        case "Silkguard":
            return silkguard(ai, sa);
        case "Past in Flames":
            return pastInFlames(ai, sa);
        case "Double Trouble":
            return doubleTrouble(ai);
        case "Waterbender's Restoration":
            return watersRestoration(ai, sa);
        default:
            return null;
        }
    }

    // -- helpers -----------------------------------------------------------------------------

    private static boolean quiet(final Player ai) {
        return ai.getGame().getStack().isEmpty();
    }

    private static boolean endOfTheirTurn(final Player ai) {
        final PhaseHandler ph = ai.getGame().getPhaseHandler();
        return ph.is(PhaseType.END_OF_TURN) && ai.equals(ph.getNextTurn());
    }

    /** After everything else this turn, or for an instant at the end of the opponent's turn, with mana that nothing in hand wants. */
    private static boolean spareMoment(final Player ai, final SpellAbility sa) {
        final int mana = sa.getPayCosts().getTotalMana() == null ? 0 : sa.getPayCosts().getTotalMana().getCMC();
        return quiet(ai) && (ai.getGame().getPhaseHandler().is(PhaseType.MAIN2, ai) || sa.getHostCard().isInstant() && endOfTheirTurn(ai))
                && TaughtCards.manaIsSpare(ai, sa, mana);
    }

    private static boolean dies(final Card c, final int damage, final Card source) {
        return c.isCreature() && damage > 0 && ComputerUtilCombat.getEnoughDamageToKill(c, damage, source, false) <= damage;
    }

    private static CardCollection byValue(final Iterable<Card> cards) {
        final CardCollection out = new CardCollection(cards);
        out.sort(Comparator.comparingInt((Card c) -> -Trade.value(c)).thenComparingInt(Card::getId));
        return out;
    }

    private static CardCollection theirs(final Player ai, final SpellAbility sa) {
        return byValue(CardLists.filter(CardUtil.getValidCardsToTarget(sa), c -> c.getController().isOpponentOf(ai)));
    }

    private static CardCollection mine(final Player ai, final SpellAbility sa) {
        return byValue(CardLists.filter(CardUtil.getValidCardsToTarget(sa), c -> c.getController().equals(ai)));
    }

    private static int power(final Card c) {
        return Math.max(0, c.getNetPower());
    }

    private static boolean aim(final SpellAbility sa, final Card... targets) {
        sa.resetTargets();
        for (final Card c : targets) {
            if (!sa.canTarget(c)) {
                sa.resetTargets();
                return false;
            }
            sa.getTargets().add(c);
        }
        return sa.isTargetNumberValid();
    }

    /** Both parts aimed, or neither. */
    private static AiAbilityDecision aimBoth(final SpellAbility sa, final Card first, final SpellAbility sub, final Card second) {
        sub.resetTargets();
        if (first == null || second == null || !aim(sa, first) || !aim(sub, second)) {
            return no(AiPlayDecision.TargetingFailed);
        }
        return yes();
    }

    private static boolean canAttackNow(final Card c) {
        return !c.isTapped() && !c.isSick() && power(c) > 0 && !c.hasKeyword(Keyword.DEFENDER);
    }

    private static CardCollection sacrifices(final Player ai, final SpellAbility sa) {
        final CostSacrifice cost = sa.getPayCosts().getCostPartByType(CostSacrifice.class);
        return CardLists.filter(CardLists.getValidCards(ai.getCardsIn(ZoneType.Battlefield), cost.getType().split(";"), ai, sa.getHostCard(), sa),
                c -> c.canBeSacrificedBy(sa, false));
    }

    /** What the opponents lose by it more than the AI does. */
    private static int swing(final Player ai, final java.util.function.Predicate<Card> hit) {
        int gain = 0;
        for (final Card c : ai.getGame().getCardsIn(ZoneType.Battlefield)) {
            if (hit.test(c)) {
                gain += c.getController().equals(ai) ? -Trade.value(c) : Trade.value(c);
            }
        }
        return gain;
    }

    private static boolean isRemovalTime(final Player ai, final SpellAbility sa, final Card foe) {
        final PhaseHandler ph = ai.getGame().getPhaseHandler();
        final boolean attacks = ph.inCombat() && ph.getCombat().isAttacking(foe);
        return quiet(ai) && (ownMain(ai) || sa.getHostCard().isInstant() && (attacks || endOfTheirTurn(ai)));
    }

    // -- amounts that are known only later ---------------------------------------------------

    /**
     * Arcane Omens, Bring to Light, Volcanic Torrent: X is the number of colors that are going to be spent, or the spells cast
     * this turn with this one among them. Before the cast it is 0, and the AI class saw a spell that does nothing. It is asked
     * again with the number that it will be.
     */
    private static AiAbilityDecision withKnownAmount(final Player ai, final SpellAbility sa) {
        final Card host = sa.getHostCard();
        for (final String name : List.of("X", "Y")) {
            final String was = host.getSVar(name);
            final int is;
            if (was.equals("Count$Converge")) {
                is = ComputerUtilMana.getConvergeCount(sa, ai);
            } else if (was.equals("Count$ThisTurnCast_Card.YouCtrl")) {
                is = AbilityUtils.calculateAmount(host, name, sa) + 1;
            } else if (was.equals("Count$LifeYouGainedThisTurn") && sa.getApi() == ApiType.GainLife) {
                is = AbilityUtils.calculateAmount(host, name, sa) + AbilityUtils.calculateAmount(host, sa.getParam("LifeAmount"), sa);
            } else if (was.equals("Count$Valid Food.YouCtrl/Twice") && sa.getApi() == ApiType.Token) {
                is = AbilityUtils.calculateAmount(host, name, sa) + 2;
            } else {
                continue;
            }
            host.setSVar(name, "Number$" + is);
            try {
                return SpellApiToAi.Converter.get(sa).canPlayWithSubs(ai, sa);
            } finally {
                host.setSVar(name, was);
            }
        }
        return null;
    }

    // -- cantrips ----------------------------------------------------------------------------

    /** Every later part is about the creature that was targeted or about the AI itself, and one of them draws a card. */
    private static boolean restDraws(final SpellAbility sa) {
        boolean draws = false;
        for (SpellAbility part = sa.getSubAbility(); part != null; part = part.getSubAbility()) {
            if (part.usesTargeting() || part.hasParam("Defined") && !part.getParam("Defined").matches("You|Targeted|ParentTarget")) {
                return false;
            }
            draws |= part.getApi() == ApiType.Draw;
        }
        return draws;
    }

    /** Pym Particles, Rile: a sorcery for one or two mana that helps a creature and draws a card. */
    private static boolean isCantripOnACreature(final SpellAbility sa) {
        if (!sa.getHostCard().isSorcery() || sa.getHostCard().getCMC() > 2 || !sa.usesTargeting() || sa.isCurse() || sa.hasParam("AILogic")
                || sa.getMinTargets() != 1 || !sa.getParamOrDefault("ValidTgts", "").matches("Creature(\\.YouCtrl)?") || !restDraws(sa)) {
            return false;
        }
        return sa.getApi() == ApiType.Pump && !sa.getParamOrDefault("NumAtt", "").startsWith("-") && !sa.getParamOrDefault("NumDef", "").startsWith("-")
                || sa.getApi() == ApiType.DealDamage && "1".equals(sa.getParam("NumDmg")) && sa.getParam("ValidTgts").endsWith("YouCtrl");
    }

    private static AiAbilityDecision cantripOnACreature(final Player ai, final SpellAbility sa) {
        final PhaseHandler ph = ai.getGame().getPhaseHandler();
        if (!ownMain(ai) || !quiet(ai) || ai.getCardsIn(ZoneType.Library).size() < 5) {
            return no(AiPlayDecision.AnotherTime);
        }
        final boolean hurts = sa.getApi() == ApiType.DealDamage;
        final CardCollection own = CardLists.filter(mine(ai, sa), c -> !hurts || !dies(c, 1, sa.getHostCard()));
        final CardCollection attackers = CardLists.filter(own, LooseEnds::canAttackNow);
        final CardCollection from = attackers.isEmpty() || !ph.is(PhaseType.MAIN1) ? own : attackers;
        if (from.isEmpty() || attackers.isEmpty() && ph.is(PhaseType.MAIN1)) {
            return no(AiPlayDecision.WaitForMain2);
        }
        final Card best = from.stream().max(Comparator.comparingInt(LooseEnds::power).thenComparingInt((Card c) -> -c.getId())).get();
        return aim(sa, best) ? yes() : no(AiPlayDecision.TargetingFailed);
    }

    /** Energybending, Quicken: an effect that hardly matters, and a card for two mana or less. */
    private static boolean isPlainCantrip(final SpellAbility sa) {
        return sa.getApi() == ApiType.Effect && !sa.usesTargeting() && !sa.hasParam("AILogic") && sa.getHostCard().getCMC() <= 2 && restDraws(sa)
                && !sa.getSVar(sa.getParamOrDefault("StaticAbilities", "")).contains("AdjustLandPlays");
    }

    // -- one creature hits another -----------------------------------------------------------

    private static AiAbilityDecision recklessRage(final Player ai, final SpellAbility sa) {
        final SpellAbility sub = sa.getSubAbility();
        final CardCollection foes = CardLists.filter(theirs(ai, sa), c -> dies(c, 4, sa.getHostCard()));
        Card own = null;
        int price = Integer.MAX_VALUE;
        for (final Card c : mine(ai, sub)) {
            final int lost = dies(c, 2, sa.getHostCard()) ? Trade.value(c) : 0;
            if (lost < price) {
                price = lost;
                own = c;
            }
        }
        if (foes.isEmpty() || own == null || Trade.value(foes.getFirst()) < WORTH_A_CARD + price || !isRemovalTime(ai, sa, foes.getFirst())) {
            return no(AiPlayDecision.TargetingFailed);
        }
        return aimBoth(sa, foes.getFirst(), sub, own);
    }

    /** "Target creature you control deals damage equal to its power to any other target and to itself." */
    private static AiAbilityDecision selfDestruct(final Player ai, final SpellAbility sa) {
        final SpellAbility sub = sa.getSubAbility();
        final CardCollection own = mine(ai, sa);
        for (final Card c : own) {
            final Player opp = ai.getWeakestOpponent();
            if (power(c) >= opp.getLife() && sub.canTarget(opp) && opp.canLoseLife() && aim(sa, c)) {
                sub.resetTargets();
                sub.getTargets().add(opp);
                return yes();
            }
        }
        Card with = null;
        Card at = null;
        int most = WORTH_A_CARD - 1;
        final CardCollection doomed = Trade.doomed(ai, sa, own);
        for (final Card foe : theirs(ai, sub)) {
            for (final Card c : own) {
                final int gain = !dies(foe, power(c), c) ? 0
                        : Trade.value(foe) - (doomed.contains(c) || !dies(c, power(c), c) ? 0 : Trade.value(c));
                if (gain > most) {
                    most = gain;
                    with = c;
                    at = foe;
                }
            }
        }
        if (with == null || !doomed.contains(with) && !isRemovalTime(ai, sa, at)) {
            return no(AiPlayDecision.TargetingFailed);
        }
        return aimBoth(sa, with, sub, at);
    }

    /** "Tap one or two target untapped creatures you control. They each deal damage equal to their power to target creature." */
    private static AiAbilityDecision coordinatedClobbering(final Player ai, final SpellAbility sa) {
        final PhaseHandler ph = ai.getGame().getPhaseHandler();
        if (!quiet(ai) || !ownMain(ai)) {
            return no(AiPlayDecision.AnotherTime);
        }
        final SpellAbility sub = sa.getSubAbility();
        final CardCollection free = CardLists.filter(mine(ai, sa), c -> power(c) > 0 && (ph.is(PhaseType.MAIN2) || !canAttackNow(c)));
        free.sort(Comparator.comparingInt(LooseEnds::power).thenComparingInt(Card::getId));
        for (final Card foe : theirs(ai, sub)) {
            if (Trade.value(foe) < WORTH_A_CARD) {
                break;
            }
            for (final Card c : free) {
                if (dies(foe, power(c), c)) {
                    return aimBoth(sa, c, sub, foe);
                }
            }
            for (final Card a : free) {
                for (final Card b : free) {
                    if (a != b && dies(foe, power(a) + power(b), a)) {
                        sub.resetTargets();
                        return aim(sa, a, b) && aim(sub, foe) ? yes() : no(AiPlayDecision.TargetingFailed);
                    }
                }
            }
        }
        return no(AiPlayDecision.TargetingFailed);
    }

    /** One of their creatures hits another one. */
    private static AiAbilityDecision mutiny(final Player ai, final SpellAbility sa) {
        if (!quiet(ai) || !ownMain(ai)) {
            return no(AiPlayDecision.AnotherTime);
        }
        final CardCollection foes = theirs(ai, sa);
        for (final Card victim : foes) {
            if (Trade.value(victim) < WORTH_A_CARD) {
                break;
            }
            for (final Card c : foes) {
                if (c != victim && c.getController().equals(victim.getController()) && dies(victim, power(c), c) && aim(sa, c)) {
                    final SpellAbility sub = sa.getSubAbility();
                    sub.resetTargets();
                    if (sub.canTarget(victim)) {
                        sub.getTargets().add(victim);
                        return yes();
                    }
                }
            }
        }
        sa.resetTargets();
        return no(AiPlayDecision.TargetingFailed);
    }

    private static AiAbilityDecision signatureSlam(final Player ai, final SpellAbility sa) {
        final SpellAbility sub = sa.getSubAbility();
        final CardCollection own = mine(ai, sa);
        if (own.isEmpty()) {
            return no(AiPlayDecision.TargetingFailed);
        }
        final Card best = own.stream().max(Comparator.comparingInt(LooseEnds::power).thenComparingInt((Card c) -> -c.getId())).get();
        final int damage = power(best) + 1 + ai.getCreaturesInPlay().stream().filter(c -> c != best && c.isModified()).mapToInt(LooseEnds::power).sum();
        final CardCollection foes = CardLists.filter(theirs(ai, sub), c -> dies(c, damage, best));
        if (foes.isEmpty() || Trade.value(foes.getFirst()) < WORTH_A_CARD || !isRemovalTime(ai, sa, foes.getFirst())) {
            return no(AiPlayDecision.TargetingFailed);
        }
        return aimBoth(sa, best, sub, foes.getFirst());
    }

    /** A creature of the AI's deals damage equal to its power to one of theirs. */
    private static AiAbilityDecision bite(final Player ai, final SpellAbility sa, final SpellAbility sub, final int more) {
        final CardCollection own = mine(ai, sa);
        for (final Card foe : theirs(ai, sub)) {
            if (Trade.value(foe) < WORTH_A_CARD) {
                break;
            }
            for (final Card c : own) {
                if (dies(foe, power(c) + more, c) && isRemovalTime(ai, sa, foe)) {
                    return aimBoth(sa, c, sub, foe);
                }
            }
        }
        return no(AiPlayDecision.TargetingFailed);
    }

    private static AiAbilityDecision removal(final Player ai, final SpellAbility sa, final java.util.function.Predicate<Card> dies) {
        sa.resetTargets();
        final CardCollection foes = CardLists.filter(theirs(ai, sa), dies::test);
        if (foes.isEmpty() || Trade.value(foes.getFirst()) < WORTH_A_CARD) {
            return no(AiPlayDecision.TargetingFailed);
        }
        final Card best = foes.getFirst();
        if (!quiet(ai) || !ComputerUtilCard.useRemovalNow(sa, best, 0, ZoneType.Graveyard)) {
            return no(AiPlayDecision.AnotherTime);
        }
        return aim(sa, best) ? yes() : no(AiPlayDecision.TargetingFailed);
    }

    // -- small and divided damage ------------------------------------------------------------

    /** "Target opponent loses 1 life and you gain 1. Up to one creature gets +1/+1, up to one gets -1/-1." */
    private static AiAbilityDecision dissectionPractice(final Player ai, final SpellAbility sa) {
        final SpellAbility plus = sa.getSubAbility().getSubAbility();
        final SpellAbility minus = plus.getSubAbility();
        final Player opp = ai.getWeakestOpponent();
        plus.resetTargets();
        minus.resetTargets();
        sa.resetTargets();
        if (!sa.canTarget(opp)) {
            return no(AiPlayDecision.TargetingFailed);
        }
        final CardCollection foes = CardLists.filter(theirs(ai, minus), c -> c.getNetToughness() - c.getDamage() <= 1);
        final boolean kills = !foes.isEmpty() && Trade.value(foes.getFirst()) >= 90 && isRemovalTime(ai, sa, foes.getFirst());
        if (!kills && opp.getLife() > 1) {
            return no(AiPlayDecision.TargetingFailed);
        }
        sa.getTargets().add(opp);
        if (kills) {
            minus.getTargets().add(foes.getFirst());
        }
        final CardCollection own = mine(ai, plus);
        if (!own.isEmpty()) {
            plus.getTargets().add(own.getFirst());
        }
        return yes();
    }

    /** -X/-X and three more with a Faerie. */
    private static AiAbilityDecision faerieFencing(final Player ai, final SpellAbility sa) {
        final int more = ai.getCreaturesInPlay().anyMatch(c -> c.getType().hasCreatureType("Faerie")) ? 3 : 0;
        final int most = ComputerUtilCost.setMaxXValue(sa, ai, false);
        sa.resetTargets();
        final CardCollection foes = CardLists.filter(theirs(ai, sa), c -> c.getNetToughness() - c.getDamage() <= most + more);
        if (foes.isEmpty() || Trade.value(foes.getFirst()) < WORTH_A_CARD) {
            return no(AiPlayDecision.TargetingFailed);
        }
        final Card best = foes.getFirst();
        sa.setXManaCostPaid(Math.max(0, best.getNetToughness() - best.getDamage() - more));
        if (!quiet(ai) || !ComputerUtilCard.useRemovalNow(sa, best, 0, ZoneType.Graveyard)) {
            return no(AiPlayDecision.AnotherTime);
        }
        return aim(sa, best) ? yes() : no(AiPlayDecision.TargetingFailed);
    }

    /** So much damage among as many of their creatures as it kills, the best of them first. For Fire Covenant it is paid with life. */
    private static AiAbilityDecision divide(final Player ai, final SpellAbility sa, final int damage, final int mostTargets) {
        final boolean life = sa.getHostCard().getName().equals("Fire Covenant");
        sa.resetTargets();
        sa.setXManaCostPaid(Math.max(1, Math.min(damage, mostTargets)));
        final List<Card> hit = new ArrayList<>();
        final List<Integer> shares = new ArrayList<>();
        int left = damage;
        int worth = 0;
        for (final Card c : theirs(ai, sa)) {
            final int needed = c.isPlaneswalker() ? c.getCurrentLoyalty() : ComputerUtilCombat.getEnoughDamageToKill(c, Math.max(0, left), sa.getHostCard(), false);
            if (left < 1 || hit.size() >= mostTargets || needed < 1 || needed > left || life && Trade.value(c) < 30 + 20 * needed) {
                continue;
            }
            hit.add(c);
            shares.add(needed);
            left -= needed;
            worth += Trade.value(c);
        }
        if (worth < WORTH_A_CARD || !isRemovalTime(ai, sa, hit.get(0))) {
            return no(AiPlayDecision.TargetingFailed);
        }
        sa.setXManaCostPaid(life ? damage - left : hit.size());
        if (!life) {
            shares.set(0, shares.get(0) + left);
        }
        for (int i = 0; i < hit.size(); i++) {
            if (!sa.canTarget(hit.get(i))) {
                sa.resetTargets();
                return no(AiPlayDecision.TargetingFailed);
            }
            sa.getTargets().add(hit.get(i));
            sa.addDividedAllocation(hit.get(i), shares.get(i));
        }
        return yes();
    }

    // -- X ------------------------------------------------------------------------------------

    private static AiAbilityDecision stolenByTheFae(final Player ai, final SpellAbility sa) {
        if (!quiet(ai) || !ownMain(ai)) {
            return no(AiPlayDecision.AnotherTime);
        }
        final int most = ComputerUtilCost.setMaxXValue(sa, ai, false);
        for (int x = most; x >= 2; x--) { // every point of X is a 1/1 flyer
            sa.setXManaCostPaid(x);
            final CardCollection foes = theirs(ai, sa);
            if (!foes.isEmpty() && aim(sa, foes.getFirst())) {
                return yes();
            }
        }
        return no(AiPlayDecision.TargetingFailed);
    }

    private static AiAbilityDecision betterOffer(final Player ai, final SpellAbility sa) {
        final int x = ComputerUtilCost.setMaxXValue(sa, ai, false);
        final Player opp = ai.getWeakestOpponent();
        sa.resetTargets();
        if (!quiet(ai) || !ai.getGame().getPhaseHandler().is(PhaseType.MAIN2, ai) || x < 3 || !sa.canTarget(opp)) {
            return no(AiPlayDecision.WaitForMain2);
        }
        sa.setXManaCostPaid(x);
        sa.getTargets().add(opp);
        return yes();
    }

    /** All creatures and planeswalkers of mana value X or less come back. */
    private static AiAbilityDecision ascendFromAvernus(final Player ai, final SpellAbility sa) {
        if (!quiet(ai) || !ownMain(ai)) {
            return no(AiPlayDecision.AnotherTime);
        }
        final int most = ComputerUtilCost.setMaxXValue(sa, ai, false);
        int best = 0;
        int worth = 0;
        for (int x = 0; x <= most; x++) {
            int gain = 0;
            for (final Card c : ai.getCardsIn(ZoneType.Graveyard)) {
                gain += (c.isCreature() || c.isPlaneswalker()) && c.getCMC() <= x ? Trade.value(c) : 0;
            }
            if (gain > worth) {
                worth = gain;
                best = x;
            }
        }
        if (worth < 250) {
            return no(AiPlayDecision.MissingNeededCards);
        }
        sa.setXManaCostPaid(best);
        return yes();
    }

    private static AiAbilityDecision divergentEquation(final Player ai, final SpellAbility sa) {
        final int most = ComputerUtilCost.setMaxXValue(sa, ai, false);
        sa.setXManaCostPaid(Math.max(1, most));
        final CardCollection back = CardUtil.getValidCardsToTarget(sa);
        back.sort(Comparator.comparingInt((Card c) -> -c.getCMC()).thenComparingInt(Card::getId));
        final int x = Math.min(Math.min(most, back.size()), ai.getMaxHandSize() - ai.getCardsIn(ZoneType.Hand).size() + 1);
        if (x < 2 || !spareMoment(ai, sa)) {
            return no(AiPlayDecision.MissingNeededCards);
        }
        sa.setXManaCostPaid(x);
        return aim(sa, back.subList(0, x).toArray(new Card[0])) ? yes() : no(AiPlayDecision.TargetingFailed);
    }

    // -- cards -------------------------------------------------------------------------------

    /** Up to one card of each of five types. */
    private static AiAbilityDecision reconstructHistory(final Player ai, final SpellAbility sa) {
        int count = 0;
        for (SpellAbility part = sa; part != null; part = part.getSubAbility()) {
            if (!part.usesTargeting()) {
                continue;
            }
            part.resetTargets();
            final CardCollection from = byValue(CardUtil.getValidCardsToTarget(part));
            if (!from.isEmpty() && part.canTarget(from.getFirst())) {
                part.getTargets().add(from.getFirst());
                count++;
            }
        }
        return count >= 2 && spareMoment(ai, sa) ? yes() : no(AiPlayDecision.MissingNeededCards);
    }

    /** Cards for the AI as long as the life is there, or the last points for an opponent with a full graveyard. */
    private static AiAbilityDecision eldritchPact(final Player ai, final SpellAbility sa) {
        if (!quiet(ai) || !ai.getGame().getPhaseHandler().is(PhaseType.MAIN2, ai)) {
            return no(AiPlayDecision.WaitForMain2);
        }
        sa.resetTargets();
        for (final Player opp : ai.getOpponents()) {
            if (opp.getCardsIn(ZoneType.Graveyard).size() >= opp.getLife() && opp.canLoseLife() && sa.canTarget(opp)) {
                sa.getTargets().add(opp);
                return yes();
            }
        }
        final int x = ai.getCardsIn(ZoneType.Graveyard).size();
        if (x < 3 || ai.getLife() - x < 10 || ai.getCardsIn(ZoneType.Hand).size() + x > ai.getMaxHandSize() + 3
                || ai.getCardsIn(ZoneType.Library).size() < x + 5 || !sa.canTarget(ai)) {
            return no(AiPlayDecision.CantPlayAi);
        }
        sa.getTargets().add(ai);
        return yes();
    }

    private static AiAbilityDecision cloneLegion(final Player ai, final SpellAbility sa) {
        if (!quiet(ai) || !ownMain(ai)) {
            return no(AiPlayDecision.AnotherTime);
        }
        Player of = null;
        int most = 250;
        for (final Player p : ai.getGame().getPlayers()) {
            final int gain = p.getCreaturesInPlay().stream().filter(c -> !c.getType().isLegendary() || !p.equals(ai)).mapToInt(Trade::value).sum();
            if (gain > most && sa.canTarget(p)) {
                most = gain;
                of = p;
            }
        }
        sa.resetTargets();
        if (of == null) {
            return no(AiPlayDecision.MissingNeededCards);
        }
        sa.getTargets().add(of);
        return yes();
    }

    /** Momentous Fall, Reckoner's Bargain, Treacherous Greed: a creature that is lost anyway, or one that is worth less than the cards. */
    private static AiAbilityDecision sacrificeForCards(final Player ai, final SpellAbility sa) {
        final CardCollection from = sacrifices(ai, sa);
        final Card given = Trade.fodder(ai, sa, from);
        if (given == null) {
            return no(AiPlayDecision.CostNotAcceptable);
        }
        final CardCollection doomed = Trade.doomed(ai, sa, from);
        return doomed.contains(given) && sa.getHostCard().isInstant() || spareMoment(ai, sa) ? yes() : no(AiPlayDecision.AnotherTime);
    }

    /** What the AI would give up for more than it is used to: three cards and six points of life. */
    static int extraPrice(final SpellAbility sa) {
        return sa.getHostCard().getName().equals("Treacherous Greed") ? 190 : 0;
    }

    /** Neoform: "search for a creature with mana value equal to 1 plus the sacrificed creature's". */
    static boolean isUpgrade(final SpellAbility sa) {
        return sa.isSpell() && sa.getApi() == ApiType.ChangeZone && !sa.hasParam("AILogic") && sa.getParamOrDefault("ChangeType", "").equals("Creature.cmcEQX")
                && sa.getSVar("X").equals("Sacrificed$CardManaCost/Plus.1") && "Battlefield".equals(sa.getParam("Destination"))
                && sa.getPayCosts().hasSpecificCostType(CostSacrifice.class);
    }

    static Card upgradeFrom(final Player ai, final SpellAbility sa, final Iterable<Card> candidates) {
        Card best = null;
        int most = 40;
        for (final Card c : candidates) {
            if (c.isToken() && c.getCMC() > 0 || c.isCommander()) {
                continue;
            }
            for (final Card up : ai.getCardsIn(ZoneType.Library)) {
                final int gain = up.isCreature() && up.getCMC() == c.getCMC() + 1 ? Trade.value(up) - Trade.value(c) : 0;
                if (gain > most) {
                    most = gain;
                    best = c;
                }
            }
        }
        return best;
    }

    /** Everyone shuffles hand and graveyard away and draws seven: for whoever has the smaller hand. */
    private static AiAbilityDecision newHands(final Player ai, final SpellAbility sa) {
        if (!quiet(ai) || !ai.getGame().getPhaseHandler().is(PhaseType.MAIN2, ai)) {
            return no(AiPlayDecision.WaitForMain2);
        }
        final int own = ai.getCardsIn(ZoneType.Hand).size() - (sa.getHostCard().isInZone(ZoneType.Hand) ? 1 : 0);
        final int opp = ai.getOpponents().stream().mapToInt(p -> p.getCardsIn(ZoneType.Hand).size()).min().orElse(0);
        return own <= 3 && (opp - own >= 2 || own <= 1 && opp >= own) ? yes() : no(AiPlayDecision.CantPlayAi);
    }

    private static AiAbilityDecision pastInFlames(final Player ai, final SpellAbility sa) {
        if (!quiet(ai) || !ownMain(ai)) {
            return no(AiPlayDecision.AnotherTime);
        }
        final CardCollection spells = CardLists.filter(ai.getCardsIn(ZoneType.Graveyard), c -> c != sa.getHostCard() && (c.isInstant() || c.isSorcery()));
        spells.sort(Comparator.comparingInt((Card c) -> c.getCMC()).thenComparingInt(Card::getId));
        int left = ComputerUtilMana.getAvailableManaEstimate(ai) - sa.getPayCosts().getTotalMana().getCMC();
        int count = 0;
        for (final Card c : spells) {
            left -= c.getCMC();
            count += left >= 0 ? 1 : 0;
        }
        return count >= 2 ? yes() : no(AiPlayDecision.MissingNeededCards);
    }

    // -- lands and sweeps --------------------------------------------------------------------

    /** Demolish, Smashing Success: a good artifact at once, anything else when there is nothing better to do with the mana. */
    private static AiAbilityDecision artifactOrLand(final Player ai, final SpellAbility sa) {
        final CardCollection theirs = CardLists.filter(theirs(ai, sa), c -> c.canBeDestroyed() && !c.isToken());
        final CardCollection things = CardLists.filter(theirs, c -> !c.isLand());
        if (!things.isEmpty() && Trade.value(things.getFirst()) >= 180 && isRemovalTime(ai, sa, things.getFirst())) {
            return aim(sa, things.getFirst()) ? yes() : no(AiPlayDecision.TargetingFailed);
        }
        if (!spareMoment(ai, sa) || ai.getCardsIn(ZoneType.Hand).size() > 4) {
            return no(AiPlayDecision.AnotherTime);
        }
        final CardCollection lands = CardLists.filter(theirs, c -> c.isLand() && (!c.isBasicLand() || c.getController().getLandsInPlay().size() <= 5));
        lands.sort(Comparator.comparing((Card c) -> c.isBasicLand()).thenComparingInt((Card c) -> -c.getSpellAbilities().size()).thenComparingInt(Card::getId));
        final Card at = !things.isEmpty() ? things.getFirst() : lands.isEmpty() ? null : lands.getFirst();
        return at != null && aim(sa, at) ? yes() : no(AiPlayDecision.TargetingFailed);
    }

    /** For the player who is ahead on the board. */
    private static AiAbilityDecision armageddon(final Player ai) {
        if (!quiet(ai) || !ownMain(ai)) {
            return no(AiPlayDecision.AnotherTime);
        }
        int lead = 0;
        for (final Card c : ai.getGame().getCardsIn(ZoneType.Battlefield)) {
            if (!c.isLand()) {
                lead += c.getController().equals(ai) ? Trade.value(c) : -Trade.value(c);
            }
        }
        final int power = ai.getCreaturesInPlay().stream().mapToInt(LooseEnds::power).sum();
        final int theirs = ai.getWeakestOpponent().getLandsInPlay().size();
        return lead >= 200 && power >= 5 && theirs >= ai.getLandsInPlay().size() - 3 && !ComputerUtil.aiLifeInDanger(ai, true, 0)
                ? yes() : no(AiPlayDecision.CantPlayAi);
    }

    private static AiAbilityDecision shakeTheFoundations(final Player ai, final SpellAbility sa) {
        final int gain = swing(ai, c -> !c.hasKeyword(Keyword.FLYING) && dies(c, 1, sa.getHostCard()));
        return quiet(ai) && ownMain(ai) && gain >= 60 || gain >= 0 && spareMoment(ai, sa) ? yes() : no(AiPlayDecision.AnotherTime);
    }

    /** X damage to all without flying; from 4 all artifacts go, and from 8 there is an 8/8. */
    private static AiAbilityDecision subterraneanTremors(final Player ai, final SpellAbility sa) {
        if (!quiet(ai) || !ownMain(ai)) {
            return no(AiPlayDecision.AnotherTime);
        }
        final int most = ComputerUtilCost.setMaxXValue(sa, ai, false);
        int best = 0;
        int worth = 0;
        for (int i = 1; i <= most; i++) {
            final int x = i;
            final int gain = swing(ai, c -> !c.hasKeyword(Keyword.FLYING) && dies(c, x, sa.getHostCard()) || x >= 4 && c.isArtifact() && c.canBeDestroyed())
                    + (x >= 8 ? 300 : 0);
            if (gain > worth) {
                worth = gain;
                best = x;
            }
        }
        if (worth < TaughtCards.WORTH_A_SWEEP) {
            return no(AiPlayDecision.CantPlayAi);
        }
        sa.setXManaCostPaid(best);
        return yes();
    }

    /** X -1/-1 counters on a creature of the AI's, X damage to each opponent and each of their creatures. */
    private static AiAbilityDecision soulImmolation(final Player ai, final SpellAbility sa) {
        if (!quiet(ai) || !ownMain(ai)) {
            return no(AiPlayDecision.AnotherTime);
        }
        final int most = ai.getCreaturesInPlay().stream().mapToInt(Card::getNetToughness).max().orElse(0);
        int best = 0;
        int worth = 0;
        for (int i = 1; i <= most; i++) {
            final int x = i;
            int price = Integer.MAX_VALUE;
            for (final Card c : ai.getCreaturesInPlay()) {
                if (c.getNetToughness() >= x) {
                    price = Math.min(price, c.getNetToughness() == x ? Trade.value(c) : 25 * x);
                }
            }
            final int gain = swing(ai, c -> c.getController().isOpponentOf(ai) && dies(c, x, sa.getHostCard())) + 8 * x - price;
            if (gain > worth) {
                worth = gain;
                best = x;
            }
        }
        if (worth < TaughtCards.WORTH_A_SWEEP) {
            return no(AiPlayDecision.CantPlayAi);
        }
        sa.setXManaCostPaid(best);
        return yes();
    }

    // -- replies and combat ------------------------------------------------------------------

    /** Whatever is on the stack goes away: for a spell that is worth a counterspell. */
    private static AiAbilityDecision answerAll(final Player ai) {
        final SpellAbility top = quiet(ai) ? null : ai.getGame().getStack().peekAbility();
        return top != null && top.isSpell() && top.getActivatingPlayer().isOpponentOf(ai) && top.getHostCard().getCMC() >= 3 ? yes() : no(AiPlayDecision.AnotherTime);
    }

    /** "Prevent all damage that would be dealt to you. It deals that much to its source": for a big attack, once the blocks are known. */
    private static AiAbilityDecision comeuppance(final Player ai) {
        final PhaseHandler ph = ai.getGame().getPhaseHandler();
        final Combat combat = ph.getCombat();
        if (!quiet(ai) || combat == null || ph.isPlayerTurn(ai) || !ph.is(PhaseType.COMBAT_DECLARE_BLOCKERS)) {
            return no(AiPlayDecision.AnotherTime);
        }
        final int damage = ai.getLife() - ComputerUtilCombat.lifeThatWouldRemain(ai, combat);
        return damage >= 8 || ComputerUtilCombat.lifeInDanger(ai, combat) ? yes() : no(AiPlayDecision.AnotherTime);
    }

    /** Before the creatures of this turn: each of them gets a +1/+1 counter and haste. */
    private static AiAbilityDecision firstDayOfClass(final Player ai, final SpellAbility sa) {
        if (!quiet(ai) || !ai.getGame().getPhaseHandler().is(PhaseType.MAIN1, ai)) {
            return no(AiPlayDecision.AnotherTime);
        }
        final int left = ComputerUtilMana.getAvailableManaEstimate(ai) - sa.getPayCosts().getTotalMana().getCMC();
        return ai.getCardsIn(ZoneType.Hand).anyMatch(c -> c.isCreature() && c.getCMC() <= left) ? yes() : no(AiPlayDecision.MissingNeededCards);
    }

    /** "Target creature gains: {T}: return target nonland permanent to its owner's hand." On one that would not attack. */
    private static AiAbilityDecision retractionHelix(final Player ai, final SpellAbility sa) {
        final PhaseHandler ph = ai.getGame().getPhaseHandler();
        if (!quiet(ai) || !ownMain(ai)) {
            return no(AiPlayDecision.AnotherTime);
        }
        final CardCollection free = CardLists.filter(mine(ai, sa), c -> !c.isTapped() && !c.isSick());
        final boolean worth = ai.getOpponents().getCardsIn(ZoneType.Battlefield).anyMatch(c -> !c.isLand() && Trade.value(c) >= WORTH_A_CARD + 30);
        if (free.isEmpty() || !worth || ph.is(PhaseType.MAIN1) && free.size() < 2) {
            return no(AiPlayDecision.TargetingFailed);
        }
        return aim(sa, free.getLast()) ? yes() : no(AiPlayDecision.TargetingFailed);
    }

    /** X creatures get a counter, and everything modified gains hexproof: for the one that the top of the stack is about to take. */
    private static AiAbilityDecision silkguard(final Player ai, final SpellAbility sa) {
        final Card saved = Rescue.savedByHexproof(ai, sa);
        if (saved == null || ComputerUtilCost.setMaxXValue(sa, ai, false) < 1) {
            return no(AiPlayDecision.AnotherTime);
        }
        sa.setXManaCostPaid(1);
        return aim(sa, saved) ? yes() : no(AiPlayDecision.TargetingFailed);
    }

    /** Waterbend X: exile X creatures until the end of turn. One that would be lost is enough. */
    private static AiAbilityDecision watersRestoration(final Player ai, final SpellAbility sa) {
        sa.setXManaCostPaid(1);
        final Card saved = Rescue.savedByHexproof(ai, sa);
        if (saved == null || saved.isToken() || !saved.getOwner().equals(ai)) {
            return no(AiPlayDecision.AnotherTime);
        }
        return aim(sa, saved) ? yes() : no(AiPlayDecision.TargetingFailed);
    }

    /** The power of the whole team is doubled: for the last points, or six more from creatures that nobody blocks. */
    private static AiAbilityDecision doubleTrouble(final Player ai) {
        final PhaseHandler ph = ai.getGame().getPhaseHandler();
        final Combat combat = ph.getCombat();
        if (!quiet(ai) || combat == null || !ph.is(PhaseType.COMBAT_DECLARE_BLOCKERS, ai)) {
            return no(AiPlayDecision.AnotherTime);
        }
        int through = 0;
        for (final Card c : combat.getAttackers()) {
            through += combat.isUnblocked(c) ? power(c) * (c.hasDoubleStrike() ? 2 : 1) : 0;
        }
        return through >= 6 || 2 * through >= ai.getWeakestOpponent().getLife() && through > 0 ? yes() : no(AiPlayDecision.AnotherTime);
    }
}
