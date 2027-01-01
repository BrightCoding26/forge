package forge.ai;

import static forge.ai.TaughtCards.no;
import static forge.ai.TaughtCards.ownMain;
import static forge.ai.TaughtCards.yes;

import java.util.Comparator;
import java.util.List;
import java.util.function.Predicate;
import java.util.function.ToIntFunction;

import forge.game.ability.ApiType;
import forge.game.card.Card;
import forge.game.card.CardCollection;
import forge.game.card.CardLists;
import forge.game.card.CardUtil;
import forge.game.combat.CombatUtil;
import forge.game.cost.CostExile;
import forge.game.phase.PhaseHandler;
import forge.game.phase.PhaseType;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.zone.ZoneType;

/**
 * More single cards like those of {@link LooseEnds}: what the card lab still found uncast. Null means "no opinion", and
 * nothing here may draw from the RNG.
 */
public final class OddJobs {
    private static final int WORTH_A_CARD = 130;

    private OddJobs() {
    }

    static AiAbilityDecision spell(final Player ai, final SpellAbility sa) {
        final Card host = sa.getHostCard();
        switch (host.getName()) {
        case "Glimpse of Nature":
            return fuel(ai, sa, Card::isCreature, 1);
        case "Rite of Harmony":
            return fuel(ai, sa, c -> c.isCreature() || c.isEnchantment(), 2);
        case "Insult": case "Insult // Injury":
            return sa.getApi() == ApiType.Effect ? doubled(ai) : null;
        case "Driven": case "Despair": case "Driven // Despair":
            return quiet(ai) && ai.getGame().getPhaseHandler().is(PhaseType.MAIN1, ai) && unblocked(ai).size() >= 2 ? yes() : no(AiPlayDecision.AnotherTime);
        case "Exponential Growth":
            return exponentialGrowth(ai, sa);
        case "Vision of Love":
            return LooseEnds.spareMoment(ai, sa) && ai.getCardsIn(ZoneType.Hand).anyMatch(c -> c != host) ? yes() : no(AiPlayDecision.AnotherTime);
        case "Crushing Disappointment":
            return LooseEnds.spareMoment(ai, sa) && ai.getLife() > 6 || quiet(ai) && ai.getWeakestOpponent().getLife() <= 2 && ai.getLife() > 2
                    ? yes() : no(AiPlayDecision.AnotherTime);
        case "Command the Dreadhorde":
            return commandTheDreadhorde(ai, sa);
        case "Rushed Rebirth":
            return rushedRebirth(ai, sa);
        case "Verdant Rebirth": case "Confront the Unknown": case "Lifecrafter's Gift":
            return smallHelp(ai, sa);
        case "Fix What's Broken":
            return fixWhatsBroken(ai, sa);
        case "Darkness Descends":
            return atLeast(ai, LooseEnds.swing(ai, c -> c.isCreature() && c.getNetToughness() - c.getDamage() <= 2), TaughtCards.WORTH_A_SWEEP);
        case "Waltz of Rage":
            return waltzOfRage(ai, sa);
        case "Corpse Explosion": case "Draconic Intervention":
            return quiet(ai) && ownMain(ai) && ammunition(ai, sa) != null ? yes() : no(AiPlayDecision.CantPlayAi);
        case "Dead Man's Chest":
            return deadMansChest(ai, sa);
        case "Fateful Handoff":
            return fatefulHandoff(ai, sa);
        case "Gravitic Punch":
            return graviticPunch(ai, sa);
        case "Channeled Force":
            return channeledForce(ai, sa);
        case "Step Between Worlds":
            return quiet(ai) && ai.getGame().getPhaseHandler().is(PhaseType.MAIN2, ai) && ai.getCardsIn(ZoneType.Hand).size() <= 3
                    && ai.getCardsIn(ZoneType.Library).size() > 8 ? yes() : no(AiPlayDecision.CantPlayAi);
        case "Justice Strike": case "Wisecrack":
            return LooseEnds.removal(ai, sa, c -> LooseEnds.dies(c, LooseEnds.power(c), c));
        case "Suspend Aggression":
            return LooseEnds.removal(ai, sa, c -> c.isToken() || c.getCMC() >= 3);
        case "Power of Persuasion":
            return LooseEnds.removal(ai, sa, c -> true);
        case "Expel from Orazca":
            return LooseEnds.removal(ai, sa, c -> c.isToken() || c.getCMC() >= 4);
        case "Monstrous Emergence": {
            final int most = CardLists.filter(ai.getCardsIn(List.of(ZoneType.Hand, ZoneType.Battlefield)), Card::isCreature).stream().mapToInt(LooseEnds::power).max().orElse(0);
            return LooseEnds.removal(ai, sa, c -> LooseEnds.dies(c, most, host));
        }
        case "Repeal":
            return repeal(ai, sa);
        case "Fatal Grudge":
            return fatalGrudge(ai, sa);
        case "Severed Strands":
            return severedStrands(ai, sa);
        case "Lie in Wait":
            return lieInWait(ai, sa);
        case "Sanguine Sacrament": {
            final int x = ComputerUtilCost.setMaxXValue(sa, ai, false);
            return x >= 3 && LooseEnds.spareMoment(ai, sa) ? yes() : no(AiPlayDecision.AnotherTime);
        }
        case "Multiple Choice": {
            final int x = Math.min(4, ComputerUtilCost.setMaxXValue(sa, ai, false));
            sa.setXManaCostPaid(x);
            return x >= 3 && quiet(ai) && ai.getGame().getPhaseHandler().is(PhaseType.MAIN2, ai) ? yes() : no(AiPlayDecision.WaitForMain2);
        }
        case "Rescue from the Underworld":
            return rescueFromTheUnderworld(ai, sa);
        case "Face Yourself":
            return faceYourself(ai, sa);
        case "Campus Renovation":
            return campusRenovation(ai, sa);
        case "Long Rest":
            return longRest(ai, sa);
        case "Storm King's Thunder":
            return stormKingsThunder(ai, sa);
        case "Dragonclaw Strike":
            return dragonclawStrike(ai, sa);
        default:
            return LastCards.spell(ai, sa);
        }
    }

    // -- helpers -----------------------------------------------------------------------------

    private static boolean quiet(final Player ai) {
        return ai.getGame().getStack().isEmpty();
    }

    private static AiAbilityDecision atLeast(final Player ai, final int gain, final int least) {
        return quiet(ai) && ownMain(ai) && gain >= least ? yes() : no(AiPlayDecision.CantPlayAi);
    }

    private static Card best(final Iterable<Card> cards, final ToIntFunction<Card> by) {
        Card best = null;
        for (final Card c : cards) {
            if (best == null || by.applyAsInt(c) > by.applyAsInt(best)) {
                best = c;
            }
        }
        return best;
    }

    private static int manaAfter(final Player ai, final SpellAbility sa) {
        return ComputerUtilMana.getAvailableManaEstimate(ai) - sa.getPayCosts().getTotalMana().getCMC();
    }

    /** The attackers that are left when every creature that can block does block, the strongest ones first. */
    private static CardCollection unblocked(final Player ai) {
        final CardCollection attackers = CardLists.filter(ai.getCreaturesInPlay(), LooseEnds::canAttackNow);
        attackers.sort(Comparator.comparingInt((Card c) -> -LooseEnds.power(c)).thenComparingInt(Card::getId));
        final CardCollection blockers = CardLists.filter(ai.getWeakestOpponent().getCreaturesInPlay(), c -> !c.isTapped());
        final CardCollection left = new CardCollection();
        for (final Card c : attackers) {
            final Card by = blockers.stream().filter(b -> CombatUtil.canBlock(c, b)).findFirst().orElse(null);
            if (by == null) {
                left.add(c);
            } else {
                blockers.remove(by);
            }
        }
        return left;
    }

    // -- cards -------------------------------------------------------------------------------

    /** "Whenever you cast a creature spell this turn, draw a card": so many of them must be castable with the rest of the mana. */
    private static AiAbilityDecision fuel(final Player ai, final SpellAbility sa, final Predicate<Card> counts, final int least) {
        if (!quiet(ai) || !ownMain(ai)) {
            return no(AiPlayDecision.AnotherTime);
        }
        final CardCollection cards = CardLists.filter(ai.getCardsIn(ZoneType.Hand), c -> c != sa.getHostCard() && counts.test(c));
        cards.sort(Comparator.comparingInt((Card c) -> c.getCMC()).thenComparingInt(Card::getId));
        int left = manaAfter(ai, sa);
        int count = 0;
        for (final Card c : cards) {
            left -= c.getCMC();
            count += left >= 0 ? 1 : 0;
        }
        return count >= least ? yes() : no(AiPlayDecision.MissingNeededCards);
    }

    /** All damage of this turn counts twice. */
    private static AiAbilityDecision doubled(final Player ai) {
        if (!quiet(ai) || !ai.getGame().getPhaseHandler().is(PhaseType.MAIN1, ai)) {
            return no(AiPlayDecision.AnotherTime);
        }
        final int through = unblocked(ai).stream().mapToInt(LooseEnds::power).sum();
        return through >= 6 || 2 * through >= ai.getWeakestOpponent().getLife() && through > 0 ? yes() : no(AiPlayDecision.CantPlayAi);
    }

    /** "Double target creature's power X times": only for the win. */
    private static AiAbilityDecision exponentialGrowth(final Player ai, final SpellAbility sa) {
        final int x = ComputerUtilCost.setMaxXValue(sa, ai, false);
        if (!quiet(ai) || !ai.getGame().getPhaseHandler().is(PhaseType.MAIN1, ai) || x < 1) {
            return no(AiPlayDecision.AnotherTime);
        }
        final Card c = best(unblocked(ai), LooseEnds::power);
        return c != null && (LooseEnds.power(c) << Math.min(x, 12)) >= ai.getWeakestOpponent().getLife() && LooseEnds.aim(sa, c)
                ? yes() : no(AiPlayDecision.CantPlayAi);
    }

    /** Creatures and planeswalkers of all graveyards, for as much life as they cost together. */
    private static AiAbilityDecision commandTheDreadhorde(final Player ai, final SpellAbility sa) {
        sa.resetTargets();
        if (!quiet(ai) || !ownMain(ai)) {
            return no(AiPlayDecision.AnotherTime);
        }
        int life = ai.getLife() - Math.max(8, ai.getStartingLife() / 3);
        int worth = 0;
        final CardCollection from = LooseEnds.byValue(CardUtil.getValidCardsToTarget(sa));
        for (final Card c : from) {
            if (c.getCMC() <= life && Trade.value(c) >= 120 && sa.canTarget(c)) {
                sa.getTargets().add(c);
                life -= c.getCMC();
                worth += Trade.value(c);
            }
        }
        if (worth < 260) {
            sa.resetTargets();
            return no(AiPlayDecision.MissingNeededCards);
        }
        return yes();
    }

    /** A creature of the AI's that is lost anyway leaves a smaller one from the library. */
    private static AiAbilityDecision rushedRebirth(final Player ai, final SpellAbility sa) {
        sa.resetTargets();
        final CardCollection lost = CardLists.filter(Trade.doomed(ai, sa, ai.getCreaturesInPlay()), c -> sa.canTarget(c)
                && ai.getCardsIn(ZoneType.Library).anyMatch(l -> l.isCreature() && l.getCMC() < c.getCMC()));
        final Card c = best(lost, Card::getCMC);
        return c != null && LooseEnds.aim(sa, c) ? yes() : no(AiPlayDecision.TargetingFailed);
    }

    /** A card or a Clue and something small for a creature: when nothing better is to be done with the mana. */
    private static AiAbilityDecision smallHelp(final Player ai, final SpellAbility sa) {
        final SpellAbility aimed = sa.usesTargeting() ? sa : sa.getSubAbility();
        final CardCollection own = LooseEnds.mine(ai, aimed);
        final CardCollection lost = Trade.doomed(ai, sa, own);
        final boolean saves = sa.getHostCard().getName().equals("Verdant Rebirth") && !lost.isEmpty();
        if (own.isEmpty() || !saves && !LooseEnds.spareMoment(ai, sa)) {
            return no(AiPlayDecision.AnotherTime);
        }
        return LooseEnds.aim(aimed, saves ? LooseEnds.byValue(lost).getFirst() : own.getFirst()) ? yes() : no(AiPlayDecision.TargetingFailed);
    }

    /** Pay X life: every artifact and creature card with mana value X comes back. */
    private static AiAbilityDecision fixWhatsBroken(final Player ai, final SpellAbility sa) {
        int best = -1;
        int worth = 180;
        for (int i = 0; i <= ai.getLife() - 7; i++) {
            final int x = i;
            final int gain = CardLists.filter(ai.getCardsIn(ZoneType.Graveyard), c -> (c.isArtifact() || c.isCreature()) && c.getCMC() == x)
                    .stream().mapToInt(Trade::value).sum() - 8 * x;
            if (gain > worth) {
                worth = gain;
                best = x;
            }
        }
        if (best < 0 || !quiet(ai) || !ownMain(ai)) {
            return no(AiPlayDecision.MissingNeededCards);
        }
        sa.setXManaCostPaid(best);
        return yes();
    }

    /** One creature of the AI's deals its power to every other creature. */
    private static AiAbilityDecision waltzOfRage(final Player ai, final SpellAbility sa) {
        sa.resetTargets();
        Card with = null;
        int most = TaughtCards.WORTH_A_SWEEP - 1;
        for (final Card c : LooseEnds.mine(ai, sa)) {
            final int gain = LooseEnds.swing(ai, d -> d != c && LooseEnds.dies(d, LooseEnds.power(c), c));
            if (gain > most) {
                most = gain;
                with = c;
            }
        }
        return with != null && quiet(ai) && ownMain(ai) && LooseEnds.aim(sa, with) ? yes() : no(AiPlayDecision.CantPlayAi);
    }

    /**
     * Corpse Explosion, Draconic Intervention: a card is exiled from the graveyard, and its power or its mana value is the
     * damage to each creature. The one that leaves the AI with the most, also when the cost is paid.
     */
    public static Card ammunition(final Player ai, final SpellAbility sa) {
        final Card host = sa == null ? null : sa.getHostCard();
        if (host == null || !sa.isSpell() || !host.getName().matches("Corpse Explosion|Draconic Intervention")) {
            return null;
        }
        final boolean power = host.getName().startsWith("Corpse");
        final CostExile cost = sa.getPayCosts().getCostPartByType(CostExile.class);
        Card best = null;
        int most = TaughtCards.WORTH_A_SWEEP - 1;
        for (final Card c : CardLists.getValidCards(ai.getCardsIn(ZoneType.Graveyard), cost.getType().split(";"), ai, host, sa)) {
            final int damage = power ? c.getNetPower() : c.getCMC();
            final int gain = c == host ? 0 : LooseEnds.swing(ai, d -> (power || !d.getType().hasCreatureType("Dragon")) && LooseEnds.dies(d, damage, host)
                    || power && d.isPlaneswalker() && d.getCurrentLoyalty() <= damage);
            if (gain > most) {
                most = gain;
                best = c;
            }
        }
        return best;
    }

    /** On the strongest of their creatures: when it dies, its power in cards comes to the AI. */
    private static AiAbilityDecision deadMansChest(final Player ai, final SpellAbility sa) {
        final Card c = best(LooseEnds.theirs(ai, sa), LooseEnds::power);
        return c != null && c.getNetPower() >= 2 && LooseEnds.spareMoment(ai, sa) && LooseEnds.aim(sa, c) ? yes() : no(AiPlayDecision.TargetingFailed);
    }

    /** "Draw cards equal to its mana value. An opponent gains control of it": a Mind Stone is fine, a dragon is not. */
    private static AiAbilityDecision fatefulHandoff(final Player ai, final SpellAbility sa) {
        sa.resetTargets();
        final int room = ai.getMaxHandSize() - ai.getCardsIn(ZoneType.Hand).size() + 1;
        final Card c = best(CardLists.filter(LooseEnds.mine(ai, sa), m -> !m.isCommander()), m -> 75 * Math.min(room, m.getCMC()) - 2 * Trade.value(m));
        return c != null && c.getCMC() >= 2 && 75 * Math.min(room, c.getCMC()) - 2 * Trade.value(c) > -110 && LooseEnds.spareMoment(ai, sa) && LooseEnds.aim(sa, c)
                ? yes() : no(AiPlayDecision.TargetingFailed);
    }

    private static AiAbilityDecision graviticPunch(final Player ai, final SpellAbility sa) {
        final Player opp = ai.getWeakestOpponent();
        final SpellAbility sub = sa.getSubAbility();
        final Card c = best(LooseEnds.mine(ai, sa), LooseEnds::power);
        if (c == null || !quiet(ai) || !(LooseEnds.power(c) >= opp.getLife() && ownMain(ai)) && !(LooseEnds.power(c) >= 4 && LooseEnds.spareMoment(ai, sa))
                || !LooseEnds.aim(sa, c)) {
            return no(AiPlayDecision.TargetingFailed);
        }
        sub.resetTargets();
        if (!sub.canTarget(opp)) {
            return no(AiPlayDecision.TargetingFailed);
        }
        sub.getTargets().add(opp);
        return yes();
    }

    /** Discard X, draw X, X damage to a creature: as many as it takes. */
    private static AiAbilityDecision channeledForce(final Player ai, final SpellAbility sa) {
        final SpellAbility sub = sa.getSubAbility();
        final int most = Math.min(ai.getCardsIn(ZoneType.Hand).size() - 1, ai.getCardsIn(ZoneType.Library).size() - 3);
        final CardCollection foes = CardLists.filter(LooseEnds.theirs(ai, sub), c -> c.isCreature() ? LooseEnds.dies(c, most, sa.getHostCard()) : c.getCurrentLoyalty() <= most);
        sa.resetTargets();
        sub.resetTargets();
        if (foes.isEmpty() || Trade.value(foes.getFirst()) < WORTH_A_CARD || !sa.canTarget(ai) || !LooseEnds.isRemovalTime(ai, sa, foes.getFirst())) {
            return no(AiPlayDecision.TargetingFailed);
        }
        final Card foe = foes.getFirst();
        sa.setXManaCostPaid(foe.isCreature() ? foe.getNetToughness() - foe.getDamage() : foe.getCurrentLoyalty());
        sa.getTargets().add(ai);
        sub.getTargets().add(foe);
        return yes();
    }

    /** Back to the hand with mana value X, and a card. */
    private static AiAbilityDecision repeal(final Player ai, final SpellAbility sa) {
        final int most = ComputerUtilCost.setMaxXValue(sa, ai, false);
        Card at = null;
        for (int x = 0; x <= most; x++) {
            sa.setXManaCostPaid(x);
            for (final Card c : LooseEnds.theirs(ai, sa)) {
                if (at == null || Trade.value(c) > Trade.value(at)) {
                    at = c;
                }
            }
        }
        if (at == null || Trade.value(at) < 90 || !LooseEnds.isRemovalTime(ai, sa, at)) {
            return no(AiPlayDecision.TargetingFailed);
        }
        sa.setXManaCostPaid(at.getCMC());
        return LooseEnds.aim(sa, at) ? yes() : no(AiPlayDecision.TargetingFailed);
    }

    /** Each opponent sacrifices a permanent of the same kind, and the AI draws: for a small one of its own. */
    private static AiAbilityDecision fatalGrudge(final Player ai, final SpellAbility sa) {
        final Card given = Trade.fodder(ai, sa, LooseEnds.sacrifices(ai, sa));
        if (given == null || !LooseEnds.spareMoment(ai, sa)) {
            return no(AiPlayDecision.CostNotAcceptable);
        }
        return ai.getWeakestOpponent().getCardsIn(ZoneType.Battlefield).anyMatch(c -> !c.isLand() && c.sharesCardTypeWith(given)) ? yes() : no(AiPlayDecision.CantPlayAi);
    }

    /** Sacrifice a creature, gain its toughness, destroy one of theirs. */
    private static AiAbilityDecision severedStrands(final Player ai, final SpellAbility sa) {
        final SpellAbility sub = sa.getSubAbility();
        sub.resetTargets();
        final CardCollection foes = CardLists.filter(LooseEnds.theirs(ai, sub), Card::canBeDestroyed);
        final Card given = best(CardLists.filter(LooseEnds.sacrifices(ai, sa), c -> !c.isCommander()), c -> -Trade.value(c));
        if (given == null || foes.isEmpty() || !quiet(ai) || !ownMain(ai) || Trade.value(foes.getFirst()) < Trade.value(given) + 60) {
            return no(AiPlayDecision.CostNotAcceptable);
        }
        return LooseEnds.aim(sub, foes.getFirst()) ? yes() : no(AiPlayDecision.TargetingFailed);
    }

    /** How much a card for that sacrifice may be worth. */
    static int extraPrice(final Player ai, final SpellAbility sa) {
        if (sa.getHostCard().getName().equals("Severed Strands")) {
            final CardCollection foes = LooseEnds.theirs(ai, sa.getSubAbility());
            return foes.isEmpty() ? 0 : Trade.value(foes.getFirst()) - 60;
        }
        return sa.getHostCard().getName().equals("Rescue from the Underworld") ? 1000 : 0; // it comes back as well
    }

    /** A creature card comes back to the hand, and its power is the damage to one of theirs. */
    private static AiAbilityDecision lieInWait(final Player ai, final SpellAbility sa) {
        final SpellAbility sub = sa.getSubAbility();
        final CardCollection back = LooseEnds.mine(ai, sa);
        if (!quiet(ai) || !ownMain(ai)) {
            return no(AiPlayDecision.AnotherTime);
        }
        for (final Card foe : LooseEnds.theirs(ai, sub)) {
            if (Trade.value(foe) < WORTH_A_CARD) {
                break;
            }
            for (final Card c : back) {
                if (LooseEnds.dies(foe, c.getNetPower(), sa.getHostCard())) {
                    return LooseEnds.aimBoth(sa, c, sub, foe);
                }
            }
        }
        return no(AiPlayDecision.TargetingFailed);
    }

    /** The creature in the graveyard and the one that is sacrificed for it both come back in the AI's next upkeep. */
    private static AiAbilityDecision rescueFromTheUnderworld(final Player ai, final SpellAbility sa) {
        final CardCollection back = LooseEnds.mine(ai, sa);
        final CardCollection given = CardLists.filter(LooseEnds.sacrifices(ai, sa), c -> !c.isCommander());
        if (back.isEmpty() || given.isEmpty() || Trade.value(back.getFirst()) < 180) {
            return no(AiPlayDecision.MissingNeededCards);
        }
        final PhaseHandler ph = ai.getGame().getPhaseHandler();
        final boolean late = quiet(ai) && ph.is(PhaseType.END_OF_TURN) && ai.equals(ph.getNextTurn()); // the shortest time without them
        return (late || !Trade.doomed(ai, sa, given).isEmpty()) && LooseEnds.aim(sa, back.getFirst()) ? yes() : no(AiPlayDecision.AnotherTime);
    }

    /** Hasty copies of all creatures of one player, until the end of the turn. */
    private static AiAbilityDecision faceYourself(final Player ai, final SpellAbility sa) {
        if (!quiet(ai) || !ai.getGame().getPhaseHandler().is(PhaseType.MAIN1, ai)) {
            return no(AiPlayDecision.AnotherTime);
        }
        sa.resetTargets();
        Player of = null;
        int most = 6;
        for (final Player p : ai.getGame().getPlayers()) {
            final int power = p.getCreaturesInPlay().stream().filter(c -> !p.equals(ai) || !c.getType().isLegendary()).mapToInt(LooseEnds::power).sum();
            if (power > most && sa.canTarget(p)) {
                most = power;
                of = p;
            }
        }
        if (of == null) {
            return no(AiPlayDecision.CantPlayAi);
        }
        sa.getTargets().add(of);
        return yes();
    }

    /** Up to one artifact or enchantment comes back, and two cards may be played until the end of the next turn. */
    private static AiAbilityDecision campusRenovation(final Player ai, final SpellAbility sa) {
        sa.resetTargets();
        if (!quiet(ai) || !ownMain(ai)) {
            return no(AiPlayDecision.AnotherTime);
        }
        final CardCollection back = LooseEnds.mine(ai, sa);
        if (!back.isEmpty() && sa.canTarget(back.getFirst())) {
            sa.getTargets().add(back.getFirst());
        }
        return !back.isEmpty() || LooseEnds.spareMoment(ai, sa) ? yes() : no(AiPlayDecision.AnotherTime);
    }

    /** X cards with different mana values back to the hand. */
    private static AiAbilityDecision longRest(final Player ai, final SpellAbility sa) {
        final int most = Math.min(ComputerUtilCost.setMaxXValue(sa, ai, false), ai.getMaxHandSize() - ai.getCardsIn(ZoneType.Hand).size() + 1);
        final CardCollection chosen = new CardCollection();
        sa.setXManaCostPaid(Math.max(1, most));
        for (final Card c : LooseEnds.byValue(CardUtil.getValidCardsToTarget(sa))) {
            if (chosen.size() < most && !c.isLand() && chosen.stream().noneMatch(o -> o.getCMC() == c.getCMC())) {
                chosen.add(c);
            }
        }
        if (chosen.size() < 2 || !LooseEnds.spareMoment(ai, sa)) {
            return no(AiPlayDecision.MissingNeededCards);
        }
        sa.setXManaCostPaid(chosen.size());
        return LooseEnds.aim(sa, chosen.toArray(new Card[0])) ? yes() : no(AiPlayDecision.TargetingFailed);
    }

    /** "When you next cast an instant or sorcery spell this turn, copy it X times": with what the best one in hand leaves of the mana. */
    private static AiAbilityDecision stormKingsThunder(final Player ai, final SpellAbility sa) {
        if (!quiet(ai) || !ownMain(ai)) {
            return no(AiPlayDecision.AnotherTime);
        }
        final int mana = ComputerUtilMana.getAvailableManaEstimate(ai) - 3;
        int most = 0;
        int x = 0;
        for (final Card c : ai.getCardsIn(ZoneType.Hand)) {
            if (c == sa.getHostCard() || !c.isInstant() && !c.isSorcery() || c.getCMC() > mana - 1 || c.getCMC() * (mana - c.getCMC()) <= most) {
                continue;
            }
            for (final SpellAbility other : c.getSpellAbilities()) {
                other.setActivatingPlayer(ai);
                if (other.isSpell() && other.getApi() != ApiType.DelayedTrigger && other.getApi() != ApiType.Mana && other.canPlay()
                        && (forge.ai.PlayerControllerAi.own(ai.getController())).getAi().canPlaySa(other) == AiPlayDecision.WillPlay) {
                    most = c.getCMC() * (mana - c.getCMC());
                    x = mana - c.getCMC();
                }
            }
        }
        if (x < 1) {
            return no(AiPlayDecision.MissingNeededCards);
        }
        sa.setXManaCostPaid(x);
        return yes();
    }

    /** Twice its power and toughness, then it fights. */
    private static AiAbilityDecision dragonclawStrike(final Player ai, final SpellAbility sa) {
        final SpellAbility sub = sa.getSubAbility();
        final Card own = best(LooseEnds.mine(ai, sa), LooseEnds::power);
        if (own == null || !quiet(ai) || !ownMain(ai)) {
            return no(AiPlayDecision.AnotherTime);
        }
        final int damage = 2 * LooseEnds.power(own);
        final CardCollection foes = CardLists.filter(LooseEnds.theirs(ai, sub), c -> LooseEnds.dies(c, damage, own)
                && !LooseEnds.dies(own, LooseEnds.power(c) - own.getNetToughness(), c));
        return !foes.isEmpty() && Trade.value(foes.getFirst()) >= WORTH_A_CARD ? LooseEnds.aimBoth(sa, own, sub, foes.getFirst()) : no(AiPlayDecision.TargetingFailed);
    }

    /** The first loss is worth more than the damage: a good creature in the AI's graveyard for a Saga that copies it three times. */
    static boolean goodFirstChapter(final Player ai, final Card card) {
        switch (card.getName()) {
        case "The Cloning of Shredder":
            return ai.getCardsIn(ZoneType.Graveyard).anyMatch(c -> c.isCreature() && Trade.value(c) >= 150);
        case "Hidetsugu Consumes All":
            return LooseEnds.swing(ai, c -> !c.isLand() && c.getCMC() <= 1 && c.canBeDestroyed()) >= -60;
        case "Love Song of Night and Day":
            return true;
        default:
            return false;
        }
    }

    /** What a sweep on entering takes, for a card that is mostly its body: Hulk, Always Angry; Rakdos, the Showstopper. */
    static boolean sweepIsFine(final Player ai, final Card card, final SpellAbility sa) {
        if (card.getName().equals("Rakdos, the Showstopper")) {
            return LooseEnds.swing(ai, c -> c.isCreature() && !c.getType().hasCreatureType("Demon") && !c.getType().hasCreatureType("Devil")
                    && !c.getType().hasCreatureType("Imp")) >= -250;
        }
        return sa.getApi() == ApiType.DestroyAll && !sa.usesTargeting() && sa.getSubAbility() == null && LostTrigger.isGoodBody(card)
                && LooseEnds.swing(ai, c -> c != card && c.canBeDestroyed() && c.isValid(sa.getParamOrDefault("ValidCards", "").split(","), ai, card, sa)) >= -130;
    }

    /**
     * Unexpected Request: "you may attach an Equipment you control to that creature"; Light of Judgment: "destroy up to one
     * Equipment attached to it"; Command the Stage: "a counter on each other Wizard token you control". There is none of it, and
     * the rest of the spell is as good as before.
     */
    static boolean mayComeToNothing(final SpellAbility part) {
        if (part.usesTargeting()) {
            return false;
        }
        switch (part.getApi()) {
        case Attach:
            return "True".equals(part.getParam("Optional"));
        case Destroy:
            return "ChosenCard".equals(part.getParam("Defined"));
        case PutCounterAll:
            return "P1P1".equals(part.getParam("CounterType")) && part.getParamOrDefault("ValidCards", "").matches("[^,]*YouCtrl[^,]*")
                    && part.getRootAbility().getApi() == ApiType.Token;
        case DelayedTrigger: // Howl of the Horde: the second copy, which is only there after an attack
            return "SpellCopy".equals(part.getParam("AILogic")) && "SpellCopy".equals(part.getRootAbility().getParam("AILogic"));
        case EndTurn: // Hurkyl's Final Meditation
            return part.getRootAbility().getApi() == ApiType.ChangeZoneAll;
        default:
            return false;
        }
    }

    /** Winding Way: "choose creature or land. Put all cards of the chosen type among the top four into your hand". */
    public static boolean choosesCreatureOrLand(final SpellAbility sa) {
        return sa.isSpell() && "Creature,Land".equals(sa.getParam("ValidTypes")) && sa.getSubAbility() != null && sa.getSubAbility().getApi() == ApiType.Dig;
    }

    public static boolean wantsLands(final Player ai) {
        return ai.getLandsInPlay().size() + ai.getCardsIn(ZoneType.Hand).stream().filter(Card::isLand).count() < 4;
    }

    /** Tymaret counts his own mana symbols once he is there. */
    public static boolean countsItself(final Card card) {
        final String toughness = card.getSVar("X");
        return toughness.startsWith("Count$Devotion.") && card.getManaCost().getCMC() > 0
                || card.getName().equals("Swampbenders") && !card.getController().getLandsInPlay().isEmpty();
    }
}
