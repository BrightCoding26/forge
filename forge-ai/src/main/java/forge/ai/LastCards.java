package forge.ai;

import forge.game.spellability.SpellAbilityPredicates;
import forge.game.spellability.Spell;
import forge.card.CardStateName;
import java.util.function.Predicate;
import static forge.ai.TaughtCards.no;
import static forge.ai.TaughtCards.ownMain;
import static forge.ai.TaughtCards.yes;

import java.util.Comparator;
import java.util.List;

import forge.game.ability.AbilityUtils;
import forge.game.ability.ApiType;
import forge.game.card.Card;
import forge.game.card.CardCollection;
import forge.game.card.CardLists;
import forge.game.card.CardUtil;
import forge.game.card.CounterEnumType;
import forge.game.combat.Combat;
import forge.game.combat.CombatUtil;
import forge.game.keyword.Keyword;
import forge.game.phase.PhaseHandler;
import forge.game.phase.PhaseType;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.zone.ZoneType;

/**
 * The cards that the card lab found uncast after {@link LooseEnds} and {@link OddJobs}. Null means "no opinion", and nothing
 * here may draw from the RNG.
 */
public final class LastCards {
    private static final int WORTH_A_CARD = 130;

    private LastCards() {
    }

    static AiAbilityDecision spell(final Player ai, final SpellAbility sa) {
        final Card host = sa.getHostCard();
        final SpellAbility sub = sa.getSubAbility();
        switch (host.getName()) {
        case "Chelonian Tackle": case "Wolf Strike": case "Spoils of the Hunt": case "Algorithmic Ferocity":
            return strike(ai, sa, sub);
        case "Time to Feed":
            return timeToFeed(ai, sa, sub.getSubAbility());
        case "Graceful Takedown":
            return gracefulTakedown(ai, sa, sub, sub.getSubAbility());
        case "Lithomantic Barrage":
            return LooseEnds.removal(ai, sa, c -> LooseEnds.dies(c, c.getColor().hasWhite() || c.getColor().hasBlue() ? 5 : 1, host));
        case "Flunk":
            return LooseEnds.removal(ai, sa, c -> c.isCreature()
                    && c.getNetToughness() - c.getDamage() <= 7 - c.getController().getCardsIn(ZoneType.Hand).size());
        case "Depressurize":
            return LooseEnds.removal(ai, sa, c -> c.getNetPower() <= 3 && c.canBeDestroyed());
        case "Baffling Defenses":
            return LooseEnds.removal(ai, sa, c -> c.getCurrentPower() >= 3 && c.getNetPower() >= 3);
        case "Awakened Awareness": // a 1/1 for the rest of the game, for two mana
            sa.setXManaCostPaid(0);
            return LooseEnds.removal(ai, sa, c -> c.isCreature() && c.getCurrentPower() + c.getCurrentToughness() >= 6);
        case "Brittle Blast":
            return LooseEnds.removal(ai, sub, c -> c.isPlaneswalker() ? c.getCurrentLoyalty() <= 5 : LooseEnds.dies(c, 5, host));
        case "Close Encounter": {
            final int most = ai.getCreaturesInPlay().stream().mapToInt(LooseEnds::power).max().orElse(0);
            return LooseEnds.removal(ai, sa, c -> LooseEnds.dies(c, most, host));
        }
        case "Charge of the Forever-Beast": {
            final int most = CardLists.filter(ai.getCardsIn(ZoneType.Hand), Card::isCreature).stream().mapToInt(LooseEnds::power).max().orElse(0);
            return LooseEnds.removal(ai, sa, c -> c.isPlaneswalker() ? c.getCurrentLoyalty() <= most : LooseEnds.dies(c, most, host));
        }
        case "Sweep Away":
            return LooseEnds.removal(ai, sa, c -> c.isToken() || c.getCMC() >= 4);
        case "True Polymorph":
            return truePolymorph(ai, sa, sub);
        case "Wildfire Howl":
            return wildfireHowl(ai, sa);
        case "Urza's Rage":
            return sa.isKicked() ? tenDamage(ai, sa) : null;
        case "Fight with Fire":
            return sa.isKicked() ? divideTen(ai, sa, sub)
                    : LooseEnds.removal(ai, sa, c -> LooseEnds.dies(c, 5, host));
        case "Lullmage's Domination":
            return SpellPlans.entrancingMelody(ai, sa);
        case "Undercity Upheaval":
            return allOnOne(ai, sa);
        case "Escape Velocity": case "Super Speed":
            return hasteAura(ai, sa);
        case "Academic Dispute":
            return academicDispute(ai, sa);
        case "Panther Pounce":
            return pantherPounce(ai, sa, sub);
        case "Become Brutes":
            return becomeBrutes(ai, sa);
        case "Hallowed Moonlight": case "Creeping Chill":
            return LooseEnds.spareMoment(ai, sa) || host.getName().equals("Creeping Chill") && quiet(ai) && ownMain(ai) && ai.getWeakestOpponent().getLife() <= 3
                    ? yes() : no(AiPlayDecision.AnotherTime);
        case "Inspire Awe":
            return fog(ai);
        case "Devour Intellect":
            return mindRot(ai, sa);
        case "Vivisection":
            return vivisection(ai, sa);
        case "Scour the Desert": {
            final Card best = best(LooseEnds.mine(ai, sa), Card::getNetToughness);
            return best != null && best.getNetToughness() >= 3 && main2(ai) && LooseEnds.aim(sa, best) ? yes() : no(AiPlayDecision.TargetingFailed);
        }
        case "Mordenkainen's Polymorph":
            return becomes(ai, sa, 4, false);
        case "Phantasmal Form":
            return becomes(ai, sa, 3, true);
        case "Taunting Challenge":
            return lure(ai, sa);
        case "Split the Spoils":
            return splitTheSpoils(ai, sa);
        case "Blow Your House Down":
            return clearTheWay(ai, sa, 3);
        case "Highly Illogical":
            return highlyIllogical(ai, sa, sub);
        case "Argothian Uprooting":
            return argothianUprooting(ai, sa);
        case "Assemble from Parts": {
            final CardCollection dead = LooseEnds.mine(ai, sa);
            return LooseEnds.spareMoment(ai, sa) && !dead.isEmpty() && Trade.value(dead.getFirst()) >= 150 && LooseEnds.aim(sa, dead.getFirst())
                    ? yes() : no(AiPlayDecision.AnotherTime);
        }
        case "Variable Solutions":
            return main2(ai) && ComputerUtilCost.setMaxXValue(sa, ai, false) >= 1 ? yes() : no(AiPlayDecision.WaitForMain2);
        case "Fatal Fissure": {
            final CardCollection lost = CardLists.filter(Trade.doomed(ai, sa, ai.getCreaturesInPlay()), c -> !c.isToken() || Trade.value(c) >= 80);
            return !lost.isEmpty() && LooseEnds.aim(sa, lost.getFirst()) ? yes() : no(AiPlayDecision.TargetingFailed);
        }
        default:
            return Stragglers.spell(ai, sa);
        }
    }

    // -- helpers -----------------------------------------------------------------------------

    private static boolean quiet(final Player ai) {
        return ai.getGame().getStack().isEmpty();
    }

    private static boolean main2(final Player ai) {
        return quiet(ai) && ai.getGame().getPhaseHandler().is(PhaseType.MAIN2, ai);
    }

    private static Card best(final Iterable<Card> cards, final java.util.function.ToIntFunction<Card> by) {
        Card best = null;
        for (final Card c : cards) {
            if (best == null || by.applyAsInt(c) > by.applyAsInt(best)) {
                best = c;
            }
        }
        return best;
    }

    private static int bonus(final SpellAbility sa, final String param) {
        final String amount = sa.getParamOrDefault(param, "0").replace("+", "");
        return AbilityUtils.calculateAmount(sa.getHostCard(), amount, sa);
    }

    // -- a creature of the AI's and one of theirs --------------------------------------------

    /** "Target creature you control gets +X/+Y. It fights (or deals damage equal to its power to) target creature you don't control." */
    private static AiAbilityDecision strike(final Player ai, final SpellAbility sa, final SpellAbility hit) {
        final boolean fight = hit.getApi() == ApiType.Fight;
        final boolean safe = sa.getParamOrDefault("KW", "").contains("Indestructible");
        for (final Card foe : LooseEnds.theirs(ai, hit)) {
            if (Trade.value(foe) < WORTH_A_CARD) {
                break;
            }
            for (final Card c : LooseEnds.mine(ai, sa)) {
                final boolean lost = fight && !safe && LooseEnds.dies(c, LooseEnds.power(foe) - bonus(sa, "NumDef"), foe);
                if (LooseEnds.dies(foe, LooseEnds.power(c) + bonus(sa, "NumAtt"), c) && (!lost || Trade.value(foe) >= Trade.value(c) + WORTH_A_CARD)
                        && LooseEnds.isRemovalTime(ai, sa, foe)) {
                    return LooseEnds.aimBoth(sa, c, hit, foe);
                }
            }
        }
        return no(AiPlayDecision.TargetingFailed);
    }

    private static AiAbilityDecision timeToFeed(final Player ai, final SpellAbility sa, final SpellAbility fight) {
        for (final Card foe : LooseEnds.theirs(ai, sa)) {
            if (Trade.value(foe) < WORTH_A_CARD) {
                break;
            }
            for (final Card c : LooseEnds.mine(ai, fight)) {
                final boolean lost = LooseEnds.dies(c, LooseEnds.power(foe), foe);
                if (LooseEnds.dies(foe, LooseEnds.power(c), c) && (!lost || Trade.value(foe) >= Trade.value(c) + WORTH_A_CARD) && LooseEnds.isRemovalTime(ai, sa, foe)) {
                    return LooseEnds.aimBoth(sa, foe, fight, c);
                }
            }
        }
        return no(AiPlayDecision.TargetingFailed);
    }

    /** "Any number of target enchanted creatures you control and up to one other deal damage equal to their power to target creature." */
    private static AiAbilityDecision gracefulTakedown(final Player ai, final SpellAbility sa, final SpellAbility other, final SpellAbility hit) {
        sa.resetTargets();
        final CardCollection enchanted = LooseEnds.mine(ai, sa);
        int damage = 0;
        for (final Card c : enchanted) {
            sa.getTargets().add(c);
            damage += LooseEnds.power(c);
        }
        final Card more = best(CardLists.filter(ai.getCreaturesInPlay(), c -> !enchanted.contains(c) && c.canBeTargetedBy(other)), LooseEnds::power);
        damage += more == null ? 0 : LooseEnds.power(more);
        final int all = damage;
        final CardCollection foes = CardLists.filter(LooseEnds.theirs(ai, hit), c -> LooseEnds.dies(c, all, c));
        other.resetTargets();
        if (foes.isEmpty() || Trade.value(foes.getFirst()) < WORTH_A_CARD || !quiet(ai) || !ownMain(ai) || !LooseEnds.aim(hit, foes.getFirst())) {
            return no(AiPlayDecision.TargetingFailed);
        }
        if (more != null) {
            other.getTargets().add(more);
        }
        return yes();
    }

    /** "Target artifact or creature becomes a copy of another": their best creature becomes the least one there is. */
    private static AiAbilityDecision truePolymorph(final Player ai, final SpellAbility sa, final SpellAbility copied) {
        final CardCollection foes = CardLists.filter(LooseEnds.theirs(ai, sa), Card::isCreature);
        if (foes.isEmpty() || !LooseEnds.isRemovalTime(ai, sa, foes.getFirst())) {
            return no(AiPlayDecision.AnotherTime);
        }
        final Card foe = foes.getFirst();
        final Card least = best(CardLists.filter(CardUtil.getValidCardsToTarget(copied), c -> c != foe && !c.getType().isLegendary()), c -> -Trade.value(c));
        final Card own = best(LooseEnds.mine(ai, sa), c -> -Trade.value(c));
        final int down = least == null ? 0 : Trade.value(foe) - Trade.value(least);
        final int up = own == null || foe.getType().isLegendary() ? 0 : Trade.value(foe) - Trade.value(own);
        if (Math.max(down, up) < WORTH_A_CARD) {
            return no(AiPlayDecision.TargetingFailed);
        }
        return down >= up ? LooseEnds.aimBoth(sa, foe, copied, least) : LooseEnds.aimBoth(sa, own, copied, foe);
    }

    // -- damage ------------------------------------------------------------------------------

    /** Two damage to each creature, and one more for any target when the opponent gets a card for it. */
    private static AiAbilityDecision wildfireHowl(final Player ai, final SpellAbility sa) {
        sa.resetTargets();
        if (!quiet(ai) || !ownMain(ai) || LooseEnds.swing(ai, c -> LooseEnds.dies(c, 2, sa.getHostCard())) < TaughtCards.WORTH_A_SWEEP) {
            return no(AiPlayDecision.CantPlayAi);
        }
        if (sa.getMinTargets() > 0) {
            final CardCollection three = CardLists.filter(LooseEnds.theirs(ai, sa), c -> LooseEnds.dies(c, 3, sa.getHostCard()) && !LooseEnds.dies(c, 2, sa.getHostCard()));
            if (three.isEmpty() || Trade.value(three.getFirst()) < WORTH_A_CARD || !LooseEnds.aim(sa, three.getFirst())) {
                return no(AiPlayDecision.TargetingFailed); // the plain spell does it
            }
        }
        return yes();
    }

    private static AiAbilityDecision tenDamage(final Player ai, final SpellAbility sa) {
        final Player foe = ai.getWeakestOpponent();
        sa.resetTargets();
        if (foe.getLife() <= 10 && quiet(ai) && sa.canTarget(foe)) {
            sa.getTargets().add(foe);
            return yes();
        }
        return LooseEnds.removal(ai, sa, c -> c.isPlaneswalker() ? c.getCurrentLoyalty() > 3 && c.getCurrentLoyalty() <= 10
                : LooseEnds.dies(c, 10, sa.getHostCard()) && !LooseEnds.dies(c, 3, sa.getHostCard()));
    }

    private static AiAbilityDecision divideTen(final Player ai, final SpellAbility sa, final SpellAbility sub) {
        final Player foe = ai.getWeakestOpponent();
        sa.resetTargets();
        sub.resetTargets();
        if (!quiet(ai) || !ownMain(ai)) {
            return no(AiPlayDecision.AnotherTime);
        }
        if (foe.getLife() <= 10 && sub.canTarget(foe)) {
            sub.getTargets().add(foe);
            sub.addDividedAllocation(foe, 10);
            return yes();
        }
        return LooseEnds.divide(ai, sub, 10, 99);
    }

    // -- helping the AI's own creatures ------------------------------------------------------

    /** "Distribute X +1/+1 counters, where X is the number of creature cards in your graveyard. Your creatures gain vigilance." */
    private static AiAbilityDecision allOnOne(final Player ai, final SpellAbility sa) {
        final int x = CardLists.filter(ai.getCardsIn(ZoneType.Graveyard), Card::isCreature).size();
        final CardCollection own = CardLists.filter(LooseEnds.mine(ai, sa), c -> c.canReceiveCounters(CounterEnumType.P1P1));
        final CardCollection ready = CardLists.filter(own, LooseEnds::canAttackNow);
        final PhaseHandler ph = ai.getGame().getPhaseHandler();
        if (x < 2 || own.isEmpty() || !quiet(ai) || !ph.is(ready.isEmpty() ? PhaseType.MAIN2 : PhaseType.MAIN1, ai)) {
            return no(AiPlayDecision.AnotherTime);
        }
        final Card c = (ready.isEmpty() ? own : ready).getFirst();
        sa.resetTargets();
        sa.getTargets().add(c); // the number of targets is only valid once the counters are dealt out
        sa.addDividedAllocation(c, x);
        return yes();
    }

    /** +1/+0 and haste for one mana: for a creature that came down this turn and that nobody can block, or the hardest hitter. */
    private static AiAbilityDecision hasteAura(final Player ai, final SpellAbility sa) {
        final PhaseHandler ph = ai.getGame().getPhaseHandler();
        if (!quiet(ai) || !ph.is(PhaseType.MAIN1, ai)) {
            return no(AiPlayDecision.AnotherTime);
        }
        final CardCollection blockers = CardLists.filter(ai.getWeakestOpponent().getCreaturesInPlay(), c -> !c.isTapped());
        final Card best = best(CardLists.filter(LooseEnds.mine(ai, sa), c -> !c.isTapped() && LooseEnds.power(c) > 0 && !c.hasKeyword(Keyword.DEFENDER)
                && blockers.stream().noneMatch(b -> CombatUtil.canBlock(c, b))), c -> LooseEnds.power(c) + (c.isSick() ? 10 : 0));
        return best != null && (best.isSick() || TaughtCards.manaIsSpare(ai, sa, 1)) && LooseEnds.aim(sa, best) ? yes() : no(AiPlayDecision.TargetingFailed);
    }

    /** "Target creature blocks this turn if able", and a lesson or a new card: for a block that only the AI wants, or for the card. */
    private static AiAbilityDecision academicDispute(final Player ai, final SpellAbility sa) {
        final PhaseHandler ph = ai.getGame().getPhaseHandler();
        final CardCollection ready = CardLists.filter(ai.getCreaturesInPlay(), LooseEnds::canAttackNow);
        if (quiet(ai) && ph.is(PhaseType.MAIN1, ai) && !ready.isEmpty()) {
            for (final Card foe : LooseEnds.theirs(ai, sa)) {
                if (!foe.isTapped() && Trade.value(foe) >= 80 && ready.stream().allMatch(c -> CombatUtil.canBlock(c, foe)
                        && LooseEnds.dies(foe, LooseEnds.power(c), c) && !LooseEnds.dies(c, LooseEnds.power(foe), foe))) {
                    return LooseEnds.aim(sa, foe) ? yes() : no(AiPlayDecision.TargetingFailed);
                }
            }
        }
        final Card any = best(CardUtil.getValidCardsToTarget(sa), c -> c.getController().equals(ai) ? 1 : 0);
        return any != null && LooseEnds.spareMoment(ai, sa) && ai.getCardsIn(ZoneType.Hand).size() >= 2 && LooseEnds.aim(sa, any)
                ? yes() : no(AiPlayDecision.AnotherTime);
    }

    /** "Target player investigates. Untap up to one creature, it gets +1/+1 and flying": a Clue for one mana. */
    private static AiAbilityDecision pantherPounce(final Player ai, final SpellAbility sa, final SpellAbility sub) {
        final CardCollection own = LooseEnds.mine(ai, sub);
        if (own.isEmpty() && sub.getMinTargets() > 0 || !LooseEnds.spareMoment(ai, sa)) {
            return no(AiPlayDecision.AnotherTime);
        }
        sa.resetTargets();
        sa.getTargets().add(ai);
        if (!own.isEmpty()) {
            final CardCollection tapped = CardLists.filter(own, Card::isTapped);
            LooseEnds.aim(sub, (tapped.isEmpty() ? own : tapped).getFirst());
        }
        return yes();
    }

    /** "One or two creatures gain haste. For each, a Monster Role (+1/+1 and trample) for it." */
    private static AiAbilityDecision becomeBrutes(final Player ai, final SpellAbility sa) {
        final CardCollection own = LooseEnds.mine(ai, sa);
        own.sort(Comparator.comparingInt((Card c) -> c.isTapped() || c.hasKeyword(Keyword.DEFENDER) ? 1 : 0).thenComparingInt((Card c) -> -LooseEnds.power(c)).thenComparingInt(Card::getId));
        if (own.isEmpty() || !quiet(ai) || !ai.getGame().getPhaseHandler().is(PhaseType.MAIN1, ai) || own.getFirst().isTapped()) {
            return no(AiPlayDecision.AnotherTime);
        }
        sa.resetTargets();
        for (final Card c : own) {
            if (sa.getTargets().size() < 2) {
                sa.getTargets().add(c);
            }
        }
        return yes();
    }

    /** It becomes an N/N with flying until the turn ends: an attacker nobody blocked hits harder, or a fight turns. */
    private static AiAbilityDecision becomes(final Player ai, final SpellAbility sa, final int size, final boolean cantrip) {
        final PhaseHandler ph = ai.getGame().getPhaseHandler();
        final Combat combat = ph.getCombat();
        if (combat == null || !ph.is(PhaseType.COMBAT_DECLARE_BLOCKERS) || !quiet(ai)) {
            return no(AiPlayDecision.AnotherTime);
        }
        final List<Card> gains = new java.util.ArrayList<>();
        int worth = 0;
        int through = 0;
        for (final Card c : combat.getAttackers()) {
            through += c.getController().equals(ai) && combat.isUnblocked(c) ? LooseEnds.power(c) : 0;
        }
        for (final Card c : LooseEnds.mine(ai, sa)) {
            int gain = 0;
            if (combat.isAttacking(c) && combat.isUnblocked(c)) {
                final int more = size - LooseEnds.power(c);
                final Player foe = combat.getDefenderPlayerByAttacker(c);
                gain = more <= 0 ? 0 : foe != null && through + more >= foe.getLife() ? 1000 : 30 * more;
            } else if (combat.isAttacking(c) || combat.isBlocking(c)) {
                final CardCollection against = combat.isAttacking(c) ? combat.getBlockers(c) : combat.getAttackersBlockedBy(c);
                if (against.size() == 1) {
                    final Card foe = against.getFirst();
                    final boolean wins = LooseEnds.dies(foe, size, c) && !LooseEnds.dies(foe, LooseEnds.power(c), c);
                    final boolean lives = LooseEnds.dies(c, LooseEnds.power(foe), foe) && LooseEnds.power(foe) < size;
                    gain = (wins ? Trade.value(foe) : 0) + (lives ? Trade.value(c) : 0);
                }
            }
            if (gain > 0 && gains.size() < sa.getMaxTargets()) {
                gains.add(c);
                worth += gain;
            }
        }
        if (worth < (cantrip ? 30 : 90)) {
            return no(AiPlayDecision.AnotherTime);
        }
        return LooseEnds.aim(sa, gains.toArray(new Card[0])) ? yes() : no(AiPlayDecision.TargetingFailed);
    }

    /** "All creatures able to block it do so": the others get through, and that is the game. */
    private static AiAbilityDecision lure(final Player ai, final SpellAbility sa) {
        final CardCollection ready = CardLists.filter(LooseEnds.mine(ai, sa), LooseEnds::canAttackNow);
        if (ready.size() < 2 || !quiet(ai) || !ai.getGame().getPhaseHandler().is(PhaseType.MAIN1, ai)) {
            return no(AiPlayDecision.AnotherTime);
        }
        final Card bait = ready.getLast();
        final int rest = ready.stream().filter(c -> c != bait).mapToInt(LooseEnds::power).sum();
        return rest >= ai.getWeakestOpponent().getLife() && LooseEnds.aim(sa, bait) ? yes() : no(AiPlayDecision.CantPlayAi);
    }

    /** "Up to three target creatures can't block this turn": for the last points of damage. */
    private static AiAbilityDecision clearTheWay(final Player ai, final SpellAbility sa, final int most) {
        final PhaseHandler ph = ai.getGame().getPhaseHandler();
        final CardCollection ready = CardLists.filter(ai.getCreaturesInPlay(), LooseEnds::canAttackNow);
        final Player foe = ai.getWeakestOpponent();
        if (ready.isEmpty() || !quiet(ai) || !ph.is(PhaseType.MAIN1, ai)) {
            return no(AiPlayDecision.AnotherTime);
        }
        final CardCollection blockers = CardLists.filter(LooseEnds.theirs(ai, sa), c -> !c.isTapped() && ready.stream().anyMatch(a -> CombatUtil.canBlock(a, c)));
        final int left = Math.max(0, CardLists.filter(foe.getCreaturesInPlay(), c -> !c.isTapped()).size() - Math.min(most, blockers.size()));
        ready.sort(Comparator.comparingInt((Card c) -> -LooseEnds.power(c)).thenComparingInt(Card::getId));
        int damage = 0;
        for (int i = left; i < ready.size(); i++) {
            damage += LooseEnds.power(ready.get(i));
        }
        if (blockers.isEmpty() || damage < foe.getLife()) {
            return no(AiPlayDecision.CantPlayAi);
        }
        return LooseEnds.aim(sa, blockers.subList(0, Math.min(most, blockers.size())).toArray(new Card[0])) ? yes() : no(AiPlayDecision.TargetingFailed);
    }

    // -- the rest ----------------------------------------------------------------------------

    private static AiAbilityDecision fog(final Player ai) {
        final PhaseHandler ph = ai.getGame().getPhaseHandler();
        return quiet(ai) && !ph.isPlayerTurn(ai) && ph.is(PhaseType.COMBAT_DECLARE_BLOCKERS) && ph.getCombat() != null
                && ComputerUtilCombat.lifeInDanger(ai, ph.getCombat()) ? yes() : no(AiPlayDecision.AnotherTime);
    }

    private static AiAbilityDecision mindRot(final Player ai, final SpellAbility sa) {
        final Player foe = ai.getWeakestOpponent();
        sa.resetTargets();
        if (!quiet(ai) || !ownMain(ai) || foe.getCardsIn(ZoneType.Hand).isEmpty() || !sa.canTarget(foe)) {
            return no(AiPlayDecision.TargetingFailed);
        }
        sa.getTargets().add(foe);
        return yes();
    }

    /** A creature for three cards. */
    private static AiAbilityDecision vivisection(final Player ai, final SpellAbility sa) {
        final CardCollection from = LooseEnds.sacrifices(ai, sa);
        final Card given = Trade.fodder(ai, sa, from);
        return given != null && main2(ai) && ai.getCardsIn(ZoneType.Library).size() > 5 ? yes() : no(given == null ? AiPlayDecision.CostNotAcceptable : AiPlayDecision.WaitForMain2);
    }

    /** What the AI would give up for three cards. */
    static int extraPrice(final SpellAbility sa) {
        return sa.getHostCard().getName().equals("Vivisection") ? 150 : 0;
    }

    /** "Exile up to five permanent cards from your graveyard, in two piles. An opponent chooses one pile for your hand": half of them. */
    private static AiAbilityDecision splitTheSpoils(final Player ai, final SpellAbility sa) {
        final CardCollection dead = CardLists.filter(LooseEnds.mine(ai, sa), c -> !c.isLand());
        if (!main2(ai) || dead.size() < 3) {
            return no(AiPlayDecision.MissingNeededCards);
        }
        return LooseEnds.aim(sa, dead.subList(0, Math.min(5, dead.size())).toArray(new Card[0])) ? yes() : no(AiPlayDecision.TargetingFailed);
    }

    /** "Counter target spell with mana value 2 or less. If it was kicked, instead counter target spell." */
    private static AiAbilityDecision highlyIllogical(final Player ai, final SpellAbility sa, final SpellAbility kicked) {
        if (quiet(ai)) {
            return no(AiPlayDecision.AnotherTime);
        }
        final SpellAbility counter = sa.getMinTargets() > 0 ? sa : kicked;
        final SpellAbility top = ComputerUtilAbility.getTopSpellAbilityOnStack(ai.getGame(), counter);
        sa.resetTargets();
        kicked.resetTargets();
        if (top == null || !top.isSpell() || !top.getActivatingPlayer().isOpponentOf(ai) || !top.isCounterableBy(counter)
                || !counter.canTargetSpellAbility(top) || top.getHostCard().getCMC() < 2) {
            return no(AiPlayDecision.TargetingFailed);
        }
        counter.getTargets().add(top);
        return yes();
    }

    /** "Put two +1/+1 counters on each of X target lands you control. They become 0/0 Elementals with haste", and come back when they die. */
    private static AiAbilityDecision argothianUprooting(final Player ai, final SpellAbility sa) {
        final CardCollection lands = LooseEnds.mine(ai, sa);
        final int x = Math.min(lands.size(), ComputerUtilCost.setMaxXValue(sa, ai, false));
        if (!main2(ai) || x < 2) {
            return no(AiPlayDecision.WaitForMain2);
        }
        sa.setXManaCostPaid(x);
        lands.sort(Comparator.comparingInt((Card c) -> c.isCreature() ? 1 : 0).thenComparingInt((Card c) -> c.isBasicLand() ? 0 : 1).thenComparingInt(Card::getId));
        return LooseEnds.aim(sa, lands.subList(0, x).toArray(new Card[0])) ? yes() : no(AiPlayDecision.TargetingFailed);
    }

    // -- costs -------------------------------------------------------------------------------

    /** The card that is shown decides how much damage is dealt: the strongest one, not the one that would be missed least. */
    static boolean showsItsPower(final SpellAbility sa) {
        return sa.getApi() == ApiType.DealDamage && sa.getSVar(sa.getParamOrDefault("NumDmg", "")).startsWith("Revealed") && sa.getSVar(sa.getParam("NumDmg")).endsWith("$CardPower");
    }

    static Card strongest(final Iterable<Card> cards) {
        return best(cards, LooseEnds::power);
    }

    /**
     * Gilded Light, Dissenter's Deliverance, Pursue Glory: a spell with cycling that has nothing to do. At the end of the
     * opponent's turn, with mana that nothing in hand wants, a new card is better than waiting for its day.
     */
    public static boolean cyclesAway(final Player ai, final SpellAbility cycling) {
        final Card c = cycling.getHostCard();
        final PhaseHandler ph = ai.getGame().getPhaseHandler();
        if (!AiController.fixesCastVetoes(ai) || !cycling.isCycling() || c.isPermanent() || !quiet(ai) || !ph.is(PhaseType.END_OF_TURN)
                || !ai.equals(ph.getNextTurn()) || cycling.getPayCosts().getTotalMana() == null
                || !TaughtCards.manaIsSpare(ai, cycling, cycling.getPayCosts().getTotalMana().getCMC())) {
            return false;
        }
        for (final SpellAbility spell : c.getSpellAbilities()) {
            if (!spell.isSpell() || spell.getApi() == null) {
                continue;
            }
            spell.setActivatingPlayer(ai);
            switch (spell.getApi()) {
            case Counter:
                return ai.getCardsIn(ZoneType.Hand).size() >= 5 || ai.getLandsInPlay().size() >= 8;
            case Pump: case PumpAll: case Effect: case Fog:
                return !spell.isCurse();
            case Destroy: case ChangeZone: case DealDamage: case GainControl:
                return spell.usesTargeting() && !spell.getTargetRestrictions().canTgtPlayer()
                        && CardUtil.getValidCardsToTarget(spell).stream().noneMatch(t -> t.getController().isOpponentOf(ai));
            default:
                return false;
            }
        }
        return false;
    }

    /**
     * Oliphaunt, Troll of Khazad-dum: without a land in hand this turn's land comes from such a card, and for one mana the new
     * land pays for it. The AI cast its spell first and then had nothing left for the land. Otherwise at the end of the
     * opponent's turn, with mana to spare.
     */
    static AiAbilityDecision landcycling(final Player ai, final SpellAbility sa) {
        final PhaseHandler ph = ai.getGame().getPhaseHandler();
        if (!needsALandFrom(ai, sa) || !quiet(ai)) {
            return null;
        }
        if (ph.is(PhaseType.MAIN1, ai) && ai.getLandsPlayedThisTurn() < ai.getMaxLandPlays()) {
            return yes();
        }
        return ph.is(PhaseType.END_OF_TURN) && ai.equals(ph.getNextTurn())
                && TaughtCards.manaIsSpare(ai, sa, sa.getPayCosts().getTotalMana().getCMC()) ? yes() : null;
    }

    private static boolean needsALandFrom(final Player ai, final SpellAbility sa) {
        return sa.isKeyword(Keyword.TYPECYCLING) && sa.getPayCosts().getTotalMana() != null && sa.getApi() == ApiType.ChangeZone
                && ai.getLandsInPlay().size() < 8 && !ai.getCardsIn(ZoneType.Hand).anyMatch(Card::isLand)
                && !CardLists.getValidCards(ai.getCardsIn(ZoneType.Library), sa.getParamOrDefault("ChangeType", "Land"), ai, sa.getHostCard(), sa)
                .filter(Card::isLand).isEmpty();
    }

    /** One mana for the land that gives it back this turn: before everything else. */
    static boolean landPaysForItself(final Player ai, final SpellAbility sa) {
        return sa.isKeyword(Keyword.TYPECYCLING) && AiController.fixesCastVetoes(ai) && ai.getGame().getPhaseHandler().is(PhaseType.MAIN1, ai)
                && needsALandFrom(ai, sa) && sa.getPayCosts().getTotalMana().getCMC() <= 1 && ai.getLandsPlayedThisTurn() < ai.getMaxLandPlays();
    }

    /**
     * Beseech the Mirror with its bargain: the card that is found is cast for free if its mana value is 4 or less. The AI fetched
     * the best card of the library, which was mostly too dear for that and went to the hand.
     */
    static Card findForAFreeCast(final Player ai, final SpellAbility sa, final CardCollection found) {
        final SpellAbility play = sa.getSubAbility();
        if (play == null || play.getApi() != ApiType.Play || !play.hasParam("WithoutManaCost") || !play.hasParam("ValidSA")
                || !"Remembered".equals(play.getParam("Defined")) || !AiController.fixesCastVetoes(ai)
                || play.getConditions() != null && !play.getConditions().areMet(play)) {
            return null;
        }
        final AiController brain = (forge.ai.PlayerControllerAi.own(ai.getController())).getAi();
        final Predicate<SpellAbility> valid = SpellAbilityPredicates.isValid(play.getParam("ValidSA").split(","), ai, sa.getHostCard(), play);
        Card best = null;
        int most = 0;
        for (final Card c : found) {
            if (c.isLand() || c.getManaCost().countX() > 0 || c.getCMC() < 2) {
                continue;
            }
            final int worth = 100 * c.getCMC() + (c.isCreature() ? ComputerUtilCard.evaluateCreature(c) : c.isPlaneswalker() ? 250 : 150);
            if (worth <= most) {
                continue;
            }
            for (final SpellAbility spell : AbilityUtils.getSpellsFromPlayEffect(c, ai, CardStateName.Original, false, valid)) {
                if (spell instanceof Spell free && !spell.isLandAbility()
                        && brain.canPlayFromEffectAI((Spell) free.copyWithNoManaCost(), false, true) == AiPlayDecision.WillPlay) {
                    best = c;
                    most = worth;
                    break;
                }
            }
        }
        return best;
    }

    /** With the kicker paid for, the spell may have nothing to do, and the plain one does: Urza's Rage was refused as soon as there were twelve lands. */
    static boolean plainToo(final Player ai, final SpellAbility plain) {
        final PhaseHandler ph = ai.getGame().getPhaseHandler();
        return AiController.fixesCastVetoes(ai) && (!ph.is(PhaseType.MAIN1, ai) || !plain.getHostCard().isPermanent() && plain.usesTargeting());
    }
}
