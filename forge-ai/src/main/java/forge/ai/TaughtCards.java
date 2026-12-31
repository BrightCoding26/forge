package forge.ai;

import forge.game.Game;
import forge.game.card.Card;
import forge.game.card.CardCollection;
import forge.game.card.CardLists;
import forge.game.card.CardPredicates;
import forge.game.card.CounterEnumType;
import forge.game.combat.Combat;
import forge.game.keyword.Keyword;
import forge.game.phase.PhaseHandler;
import forge.game.phase.PhaseType;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.zone.ZoneType;

/**
 * Cards the AI is taught one at a time: when to cast this very card, and at what.
 *
 * SpecialCardAi holds the same kind of knowledge, but a card reaches it through an AILogic$ in its script, and
 * a script is read with the fork's fixes on or off. These are asked only with them on
 * ({@link AiController#fixesCastVetoes}), before the ability's own AI, so a run without the fixes plays as it
 * always did. See aiplay/FIXES.md in the simulator's repository for why each card is here.
 *
 * Nothing here may draw from the RNG: a decision that is only thought about must not move the rest of the game.
 */
public final class TaughtCards {
    /** What a card is worth, in the units of ComputerUtilCard.evaluateCreature: a sweep must gain this much. */
    private static final int WORTH_A_SWEEP = 200;
    private static final int LIFE_POINT = 12;

    private TaughtCards() {
    }

    /** The decision for a taught card, or null for every other: its ability's own AI decides. */
    static AiAbilityDecision canPlay(final Player ai, final SpellAbility sa) {
        if (!sa.isSpell() || sa.getHostCard() == null) {
            return null;
        }
        switch (sa.getHostCard().getName()) {
        case "Toxic Deluge":
            return toxicDeluge(ai, sa);
        case "The Meathook Massacre":
            return meathookMassacre(ai, sa);
        case "Victimize":
            return victimize(ai, sa);
        case "Diabolic Intent":
            return diabolicIntent(ai, sa);
        case "Jolted Awake":
            return joltedAwake(ai, sa);
        case "Confiscation Coup":
            return confiscationCoup(ai, sa);
        case "Rally the Ancestors":
            return rallyTheAncestors(ai, sa);
        case "Time Stop":
            return timeStop(ai);
        case "Last March of the Ents":
            return lastMarchOfTheEnts(ai, sa);
        case "Seize the Storm":
            return seizeTheStorm(ai);
        default:
            return null;
        }
    }

    private static AiAbilityDecision yes() {
        return new AiAbilityDecision(100, AiPlayDecision.WillPlay);
    }

    private static AiAbilityDecision no(final AiPlayDecision why) {
        return new AiAbilityDecision(0, why);
    }

    private static boolean ownMain(final Player ai) {
        final PhaseHandler ph = ai.getGame().getPhaseHandler();
        return ph.is(PhaseType.MAIN1, ai) || ph.is(PhaseType.MAIN2, ai);
    }

    // -- sweeps of -X/-X ---------------------------------------------------------------------

    private static boolean diesTo(final Card c, final int x) {
        return c.getNetToughness() <= x
                || (ComputerUtilCombat.getDamageToKill(c, false) <= x && !c.hasKeyword(Keyword.INDESTRUCTIBLE));
    }

    /** What the opponents lose to -x/-x on every creature, less what the AI loses. */
    private static int sweepGain(final Player ai, final int x) {
        final CardCollection theirs = CardLists.filter(ai.getOpponents().getCreaturesInPlay(), c -> diesTo(c, x));
        final CardCollection ours = CardLists.filter(ai.getCreaturesInPlay(), c -> diesTo(c, x));
        return ComputerUtilCard.evaluateCreatureList(theirs) - ComputerUtilCard.evaluateCreatureList(ours);
    }

    /**
     * "As an additional cost, pay X life. All creatures get -X/-X." The script does not call it a curse, so the AI
     * took it for a pump of its own creatures: refused almost always, and cast for X = 0 or into its own board when
     * not. X is the least that gains the most.
     */
    private static AiAbilityDecision toxicDeluge(final Player ai, final SpellAbility sa) {
        if (!ownMain(ai)) {
            return no(AiPlayDecision.AnotherTime);
        }
        final boolean desperate = ComputerUtil.aiLifeInDanger(ai, true, 0);
        final int most = Math.min(ai.getLife() - (desperate ? 1 : 5), 13);
        int best = 0;
        int bestGain = 0;
        for (int x = 1; x <= most; x++) {
            final int gain = sweepGain(ai, x) - LIFE_POINT * x;
            if (gain > bestGain) {
                best = x;
                bestGain = gain;
            }
        }
        if (best == 0 || !ai.canPayLife(best, false, sa) || bestGain < (desperate ? 1 : WORTH_A_SWEEP)) {
            return no(AiPlayDecision.CantPlayAi);
        }
        sa.setXManaCostPaid(best);
        return yes();
    }

    /**
     * "{X}{B}{B}. When this enters, each creature gets -X/-X." The AI always paid all its mana for X, so its own board
     * died with the opponent's whenever it had mana to spare, and the card then looked bad. The least X that gains the most.
     */
    private static AiAbilityDecision meathookMassacre(final Player ai, final SpellAbility sa) {
        if (!ownMain(ai)) {
            return no(AiPlayDecision.AnotherTime);
        }
        final int most = ComputerUtilCost.setMaxXValue(sa, ai, false);
        int best = 0;
        int bestGain = 0;
        for (int x = 1; x <= most; x++) {
            final int gain = sweepGain(ai, x);
            if (gain > bestGain) {
                best = x;
                bestGain = gain;
            }
        }
        if (best == 0 || bestGain <= WORTH_A_SWEEP) {
            return no(most <= 0 ? AiPlayDecision.CantAffordX : AiPlayDecision.CantPlayAi);
        }
        sa.setXManaCostPaid(best);
        return yes();
    }

    // -- the graveyard -----------------------------------------------------------------------

    /** "Sacrifice a creature. If you do, return two target creature cards from your graveyard, tapped." */
    private static AiAbilityDecision victimize(final Player ai, final SpellAbility sa) {
        final SpellAbility rise = sa.getSubAbility();
        final CardCollection fodder = CardLists.filter(ai.getCreaturesInPlay(), CardPredicates.canBeSacrificedBy(sa, true));
        if (!ownMain(ai) || rise == null || fodder.isEmpty()) {
            return no(AiPlayDecision.MissingNeededCards);
        }
        rise.resetTargets();
        final CardCollection back = CardLists.filter(ai.getCardsIn(ZoneType.Graveyard), c -> c.isCreature() && rise.canTarget(c));
        if (back.size() < 2) {
            return no(AiPlayDecision.TargetingFailed);
        }
        ComputerUtilCard.sortByEvaluateCreature(back);
        final int gain = ComputerUtilCard.evaluateCreature(back.get(0)) + ComputerUtilCard.evaluateCreature(back.get(1))
                - ComputerUtilCard.evaluateCreature(ComputerUtilCard.getWorstCreatureAI(fodder));
        if (gain < 150) {
            return no(AiPlayDecision.CantPlayAi);
        }
        rise.getTargets().add(back.get(0));
        rise.getTargets().add(back.get(1));
        return yes();
    }

    /** "As an additional cost, sacrifice a creature. Search your library for a card." Worth a small creature. */
    private static AiAbilityDecision diabolicIntent(final Player ai, final SpellAbility sa) {
        final CardCollection fodder = CardLists.filter(ai.getCreaturesInPlay(), CardPredicates.canBeSacrificedBy(sa, false));
        if (!ownMain(ai) || fodder.isEmpty()) {
            return no(AiPlayDecision.CostNotAcceptable);
        }
        final Card worst = ComputerUtilCard.getWorstCreatureAI(fodder);
        if (worst.isCommander() || (!worst.isToken() && ComputerUtilCard.evaluateCreature(worst) > 160)) {
            return no(AiPlayDecision.CostNotAcceptable);
        }
        return yes();
    }

    /** "Choose up to one artifact or creature card in your graveyard. You get EE, then may pay its mana value to return it." */
    private static AiAbilityDecision joltedAwake(final Player ai, final SpellAbility sa) {
        final int energy = ai.getCounters(CounterEnumType.ENERGY) + 2;
        sa.resetTargets();
        final CardCollection back = CardLists.filter(ai.getCardsIn(ZoneType.Graveyard),
                c -> c.getCMC() <= energy && sa.canTarget(c));
        final Card best = ComputerUtilCard.getBestAI(back);
        if (!ownMain(ai) || best == null) {
            return no(AiPlayDecision.TargetingFailed);
        }
        sa.getTargets().add(best);
        return yes();
    }

    /** "Choose target artifact or creature. You get EEEE, then may pay its mana value in energy to gain control of it." */
    private static AiAbilityDecision confiscationCoup(final Player ai, final SpellAbility sa) {
        final SpellAbility gain = sa.getSubAbility();
        if (!ownMain(ai) || gain == null) {
            return no(AiPlayDecision.AnotherTime);
        }
        final int energy = ai.getCounters(CounterEnumType.ENERGY) + 4;
        gain.resetTargets();
        final CardCollection theirs = CardLists.filter(ai.getOpponents().getCardsIn(ZoneType.Battlefield),
                c -> c.getCMC() <= energy && gain.canTarget(c)
                        && (c.isCreature() ? ComputerUtilCard.evaluateCreature(c) >= 170 : c.getCMC() >= 3));
        final Card best = ComputerUtilCard.getBestAI(theirs);
        if (best == null) {
            return no(AiPlayDecision.TargetingFailed);
        }
        gain.getTargets().add(best);
        return yes();
    }

    /**
     * "{X}{W}{W} instant. Return each creature card with mana value X or less from your graveyard to the battlefield.
     * Exile them at the beginning of your next upkeep." They block for a turn, or enter for what they do on entering.
     */
    private static AiAbilityDecision rallyTheAncestors(final Player ai, final SpellAbility sa) {
        final Game game = ai.getGame();
        final PhaseHandler ph = game.getPhaseHandler();
        final boolean surprise = ph.getPlayerTurn().isOpponentOf(ai) && ph.is(PhaseType.COMBAT_DECLARE_ATTACKERS)
                && game.getCombat() != null && !game.getCombat().getAttackersOf(ai).isEmpty();
        if (!game.getStack().isEmpty() || !(surprise || ph.is(PhaseType.MAIN2, ai))) {
            return no(AiPlayDecision.AnotherTime);
        }
        final int most = ComputerUtilCost.setMaxXValue(sa, ai, false);
        int best = -1;
        int bestValue = 0;
        int count = 0;
        for (int x = 0; x <= most; x++) {
            final int limit = x;
            final CardCollection back = CardLists.filter(ai.getCardsIn(ZoneType.Graveyard),
                    c -> c.isCreature() && c.getCMC() <= limit);
            final int value = ComputerUtilCard.evaluateCreatureList(back)
                    + 100 * CardLists.count(back, c -> c.hasETBTrigger(true));
            if (value > bestValue) {
                best = x;
                bestValue = value;
                count = back.size();
            }
        }
        // for one turn only, so it takes a crowd, or fewer when they save the AI
        final int needed = surprise && ComputerUtilCombat.lifeInDanger(ai, game.getCombat()) ? 1 : 3;
        if (best < 0 || count < needed) {
            return no(AiPlayDecision.MissingNeededCards);
        }
        sa.setXManaCostPaid(best);
        return yes();
    }

    // -- the rest ----------------------------------------------------------------------------

    /**
     * "End the turn." In the opponent's upkeep it takes their whole turn from them; later it still answers an attack
     * that would kill, or a spell that costs at least four.
     */
    private static AiAbilityDecision timeStop(final Player ai) {
        final Game game = ai.getGame();
        final PhaseHandler ph = game.getPhaseHandler();
        if (!ph.getPlayerTurn().isOpponentOf(ai)) {
            return no(AiPlayDecision.AnotherTime);
        }
        if (!game.getStack().isEmpty()) {
            final SpellAbility top = game.getStack().peekAbility();
            return top.isSpell() && top.getActivatingPlayer().isOpponentOf(ai) && top.getHostCard().getCMC() >= 4
                    ? yes() : no(AiPlayDecision.AnotherTime);
        }
        if (ph.is(PhaseType.UPKEEP)) {
            return yes();
        }
        final Combat combat = game.getCombat();
        return combat != null && ph.is(PhaseType.COMBAT_DECLARE_BLOCKERS) && ComputerUtilCombat.lifeInDanger(ai, combat)
                ? yes() : no(AiPlayDecision.AnotherTime);
    }

    /** "Draw cards equal to the greatest toughness among creatures you control, then put creatures from your hand into play." */
    private static AiAbilityDecision lastMarchOfTheEnts(final Player ai, final SpellAbility sa) {
        int draw = 0;
        for (final Card c : ai.getCreaturesInPlay()) {
            draw = Math.max(draw, c.getNetToughness());
        }
        if (!ownMain(ai) || draw < 2 || draw >= ai.getCardsIn(ZoneType.Library).size()) {
            return no(AiPlayDecision.MissingNeededCards);
        }
        return yes();
    }

    /** A trampling token as big as the number of instants and sorceries in the graveyard; this one joins them. */
    private static AiAbilityDecision seizeTheStorm(final Player ai) {
        final int size = 1 + CardLists.count(ai.getCardsIn(ZoneType.Graveyard), c -> c.isInstant() || c.isSorcery())
                + CardLists.count(ai.getCardsIn(ZoneType.Exile), c -> c.hasKeyword(Keyword.FLASHBACK));
        if (!ownMain(ai) || size < 3) {
            return no(AiPlayDecision.MissingNeededCards);
        }
        return yes();
    }
}
