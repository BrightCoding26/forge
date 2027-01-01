package forge.ai;

import java.util.List;
import java.util.Locale;
import java.util.stream.StreamSupport;

import forge.game.ability.AbilityUtils;
import forge.game.ability.ApiType;
import forge.game.card.Card;
import forge.game.card.CardCollection;
import forge.game.card.CardLists;
import forge.game.card.CardUtil;
import forge.game.cost.CostExile;
import forge.game.phase.PhaseHandler;
import forge.game.phase.PhaseType;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.zone.ZoneType;

import static forge.ai.TaughtCards.no;
import static forge.ai.TaughtCards.ownMain;
import static forge.ai.TaughtCards.yes;

/**
 * Activated abilities of a kind the AI never used, judged by what the ability does and not by the card's name. Like in
 * {@link TaughtCards}, null means "no opinion", and nothing here may draw from the RNG.
 */
public final class AbilityPlans {
    /** A creature that is worth less than this may be given up for a card of the opponent's hand. */
    private static final int SMALL_CREATURE = 150;

    private AbilityPlans() {
    }

    static AiAbilityDecision ability(final Player ai, final SpellAbility sa) {
        if (!sa.isActivatedAbility() || sa.isPwAbility()) {
            return null;
        }
        final Card host = sa.getHostCard();
        final boolean fromHand = host.isInZone(ZoneType.Hand);
        switch (sa.getApi()) {
        case Effect:
            return fromHand && sa.usesTargeting() && exilesItselfFromHand(sa) ? landForNow(ai, sa) : letsAllThrough(sa) ? allThrough(ai, sa) : null;
        case Token:
            return fromHand && !"AlwaysOnDiscard".equals(sa.getParam("AILogic")) ? tokensFromHand(ai, sa) : null;
        case GenericChoice:
            return choiceForUse(ai, sa);
        case PutCounter:
            if (onlyManaOrTap(sa) && "You".equals(sa.getParam("Defined")) && "ENERGY".equals(sa.getParam("CounterType"))) {
                return whenIdle(ai, sa) ? yes() : no(AiPlayDecision.AnotherTime); // Consulate Turret: it looked for a card to put them on
            }
            return fromHand && "X".equals(sa.getParam("CounterNum")) && sa.getSubAbility() != null && sa.getSubAbility().getApi() == ApiType.Animate
                    ? landBecomesCreature(ai, sa) : null;
        case RollDice:
            return !onlyManaOrTap(sa) ? null : whenIdle(ai, sa) ? yes() : no(AiPlayDecision.AnotherTime);
        case Discard:
            return sacrificesItself(sa) && sa.usesTargeting() ? discardForItself(ai, sa) : null;
        case LoseLife:
            return sacrificesItself(sa) && sa.usesTargeting() ? drainForItself(ai, sa) : null;
        case SetState:
            return sa.usesTargeting() && sa.getParamOrDefault("ValidTgts", "").startsWith("Incubator") ? hatch(ai, sa) : null;
        case ChangeZone:
            return leavesForAMoment(sa) ? outOfDanger(ai, sa) : null;
        default:
            return null;
        }
    }

    // -- what they have in common ------------------------------------------------------------

    private static boolean quiet(final Player ai) {
        return ai.getGame().getStack().isEmpty();
    }

    private static boolean sorcerySpeed(final SpellAbility sa) {
        return "True".equals(sa.getParam("SorcerySpeed"));
    }

    /** The end of the opponent's turn, when the mana has no other use, or the second main phase when it has to be the AI's own turn. */
    private static boolean whenIdle(final Player ai, final SpellAbility sa) {
        final PhaseHandler ph = ai.getGame().getPhaseHandler();
        return quiet(ai) && (sorcerySpeed(sa) ? ph.is(PhaseType.MAIN2, ai) : ph.is(PhaseType.END_OF_TURN) && ai.equals(ph.getNextTurn()));
    }

    /** Nothing but mana and tapping, and not free: what is free could be used without end. */
    private static boolean onlyManaOrTap(final SpellAbility sa) {
        return (sa.getPayCosts().hasManaCost() || sa.getPayCosts().hasTapCost()) && sa.getPayCosts().getCostParts().stream().allMatch(p -> p instanceof forge.game.cost.CostPartMana
                || p instanceof forge.game.cost.CostTap);
    }

    private static boolean sacrificesItself(final SpellAbility sa) {
        return ComputerUtilCost.isSacrificeSelfCost(sa.getPayCosts());
    }

    private static boolean exilesItselfFromHand(final SpellAbility sa) {
        return sa.getPayCosts().getCostParts().stream().anyMatch(p -> p instanceof CostExile e && e.payCostFromSource());
    }

    /** The AI will not get to cast it from its hand in the next two turns. */
    private static boolean outOfReach(final Player ai, final Card card) {
        return card.getCMC() > ai.getLandsInPlay().size() + 2;
    }

    /** Transmutation Font: one token or another, for a tap. Polygraph Orb: an opponent loses life or something else. */
    private static AiAbilityDecision choiceForUse(final Player ai, final SpellAbility sa) {
        final boolean forTheAi = onlyManaOrTap(sa) && "You".equals(sa.getParam("Defined")) && sa.getAdditionalAbilityList("Choices").stream()
                .allMatch(c -> c.getApi() == ApiType.Token && c.getParamOrDefault("TokenOwner", "You").equals("You"));
        final boolean atOpponents = "Opponent".equals(sa.getParam("Defined")) && sa.getAdditionalAbilityList("Choices").stream()
                .allMatch(c -> c.getApi() == ApiType.LoseLife || c.getApi() == ApiType.DealDamage);
        return !forTheAi && !atOpponents ? null : whenIdle(ai, sa) ? yes() : no(AiPlayDecision.AnotherTime);
    }

    /** The token it has fewest of, or null when the choice is not between tokens. */
    public static SpellAbility rarestToken(final Player ai, final SpellAbility sa, final List<SpellAbility> choices) {
        if (!AiController.fixesCastVetoes(ai) || !sa.isActivatedAbility() || choices.stream().anyMatch(c -> c.getApi() != ApiType.Token)) {
            return null;
        }
        SpellAbility best = null;
        long fewest = Long.MAX_VALUE;
        for (final SpellAbility c : choices) {
            final String script = c.getParamOrDefault("TokenScript", "");
            final long have = ai.getCardsIn(ZoneType.Battlefield).stream().filter(t -> t.isToken() && StreamSupport.stream(t.getType().getSubtypes().spliterator(), false)
                    .anyMatch(s -> script.contains(s.toLowerCase(Locale.ROOT)))).count();
            if (have < fewest) {
                best = c;
                fewest = have;
            }
        }
        return best;
    }

    // -- from the hand -----------------------------------------------------------------------

    /** Emrakul, the Exigent Doom; Glamorous Outlaw and its cycle: a land makes more mana, and the card can be cast from exile later. */
    private static AiAbilityDecision landForNow(final Player ai, final SpellAbility sa) {
        if (!whenIdle(ai, sa) && !ai.getGame().getPhaseHandler().is(PhaseType.MAIN2, ai) || !quiet(ai)) {
            return no(AiPlayDecision.AnotherTime);
        }
        if (sa.getHostCard().getCMC() <= ai.getLandsInPlay().size()) {
            return no(AiPlayDecision.AnotherTime); // cast it instead
        }
        sa.resetTargets();
        final CardCollection lands = CardLists.filter(CardUtil.getValidCardsToTarget(sa), c -> c.getController().equals(ai));
        final Card land = lands.stream().filter(Card::isBasicLand).findFirst().orElse(lands.isEmpty() ? null : lands.get(0));
        if (land == null) {
            return no(AiPlayDecision.TargetingFailed);
        }
        sa.getTargets().add(land);
        return yes();
    }

    /** Born to Drive: tokens instead of a card that has nothing to do yet. */
    private static AiAbilityDecision tokensFromHand(final Player ai, final SpellAbility sa) {
        if (!whenIdle(ai, sa)) {
            return no(AiPlayDecision.AnotherTime);
        }
        final Card host = sa.getHostCard();
        return outOfReach(ai, host) || host.isAura() && ai.getCreaturesInPlay().isEmpty() ? yes() : no(AiPlayDecision.CantPlayAi);
    }

    /** Roaring Earth: a land becomes a creature for good, big enough to be worth the risk and with lands to spare. */
    private static AiAbilityDecision landBecomesCreature(final Player ai, final SpellAbility sa) {
        if (!whenIdle(ai, sa) || ai.getLandsInPlay().size() < 7) {
            return no(AiPlayDecision.AnotherTime);
        }
        final int most = ComputerUtilCost.setMaxXValue(sa, ai, false);
        sa.resetTargets();
        final CardCollection lands = CardLists.filter(CardUtil.getValidCardsToTarget(sa), c -> c.getController().equals(ai));
        if (most < 4 || lands.isEmpty()) {
            return no(AiPlayDecision.CantAffordX);
        }
        sa.setXManaCostPaid(most);
        sa.getTargets().add(lands.stream().filter(Card::isBasicLand).findFirst().orElse(lands.get(0)));
        return yes();
    }

    // -- a permanent for it ------------------------------------------------------------------

    /** Pilfering Imp, Liliana's Steward: a small creature for a card of the opponent's hand. */
    private static AiAbilityDecision discardForItself(final Player ai, final SpellAbility sa) {
        if (!ownMain(ai) || !quiet(ai)) {
            return no(AiPlayDecision.AnotherTime);
        }
        final Card host = sa.getHostCard();
        if (host.isCreature() && ComputerUtilCard.evaluateCreature(host) > SMALL_CREATURE) {
            return no(AiPlayDecision.CostNotAcceptable);
        }
        sa.resetTargets();
        final boolean aiChooses = sa.getParamOrDefault("Mode", "").endsWith("YouChoose");
        for (final Player opp : ai.getOpponents()) {
            final int cards = opp.getCardsIn(ZoneType.Hand).size();
            // one of many is their worst card, one of two is a good one
            if (sa.canTarget(opp) && cards > 0 && (aiChooses ? cards >= 2 : cards <= 2)) {
                sa.getTargets().add(opp);
                return yes();
            }
        }
        return no(AiPlayDecision.TargetingFailed);
    }

    /** Midnight Snack: when it is the last of their life, or a good part of it. */
    private static AiAbilityDecision drainForItself(final Player ai, final SpellAbility sa) {
        if (!quiet(ai)) {
            return no(AiPlayDecision.AnotherTime);
        }
        sa.resetTargets();
        for (final Player opp : ai.getOpponents()) {
            if (sa.canTarget(opp) && opp.canLoseLife()) {
                sa.getTargets().add(opp);
                final int life = AbilityUtils.calculateAmount(sa.getHostCard(), sa.getParam("LifeAmount"), sa);
                if (life >= opp.getLife() || life >= 5 && !sa.getHostCard().isCreature()) {
                    return yes();
                }
                sa.resetTargets();
            }
        }
        return no(AiPlayDecision.CantPlayAi);
    }

    // -- the board ---------------------------------------------------------------------------

    private static boolean letsAllThrough(final SpellAbility sa) {
        final String statics = sa.getParam("StaticAbilities");
        if (statics == null || sa.usesTargeting() || statics.contains(",")) {
            return false;
        }
        final String text = sa.getSVar(statics);
        return text.contains("CantBlockBy") && text.contains("ValidAttacker$ Creature.YouCtrl") && !text.contains("ValidBlocker");
    }

    /** Tezzeret's Gatebreaker: nothing can be blocked, in the turn in which that wins. */
    private static AiAbilityDecision allThrough(final Player ai, final SpellAbility sa) {
        final PhaseHandler ph = ai.getGame().getPhaseHandler();
        if (!ph.is(PhaseType.MAIN1, ai) || !quiet(ai)) {
            return no(AiPlayDecision.AnotherTime);
        }
        int damage = 0;
        for (final Card c : ai.getCreaturesInPlay()) {
            damage += c != sa.getHostCard() && ComputerUtilCombat.canAttackNextTurn(c) && !c.isTapped() && !c.isSick() ? Math.max(0, c.getNetCombatDamage()) : 0;
        }
        final int attack = damage;
        return ai.getOpponents().anyMatch(o -> attack >= o.getLife()) ? yes() : no(AiPlayDecision.CantPlayAi);
    }

    /** Progenitor Exarch, Elvish Vatkeeper: the Incubator with the most counters becomes a creature. */
    private static AiAbilityDecision hatch(final Player ai, final SpellAbility sa) {
        if (!whenIdle(ai, sa) && !ai.getGame().getPhaseHandler().is(PhaseType.MAIN2, ai) || !quiet(ai)) {
            return no(AiPlayDecision.AnotherTime);
        }
        sa.resetTargets();
        final Card egg = CardUtil.getValidCardsToTarget(sa).stream().filter(c -> c.getController().equals(ai) && !c.isCreature() && c.getNumAllCounters() > 0)
                .max((a, b) -> Integer.compare(a.getNumAllCounters(), b.getNumAllCounters())).orElse(null);
        if (egg == null) {
            return no(AiPlayDecision.TargetingFailed);
        }
        sa.getTargets().add(egg);
        return yes();
    }

    private static boolean leavesForAMoment(final SpellAbility sa) {
        return "Self".equals(sa.getParam("Defined")) && "Battlefield".equals(sa.getParam("Origin")) && "Exile".equals(sa.getParam("Destination"))
                && !sa.usesTargeting() && sa.getSubAbility() != null && sa.getSubAbility().getApi() == ApiType.DelayedTrigger;
    }

    /** Nezahal: gone until the end of the turn, when something would destroy or exile it. */
    private static AiAbilityDecision outOfDanger(final Player ai, final SpellAbility sa) {
        return !quiet(ai) && ComputerUtil.predictThreatenedObjects(ai, sa, true).contains(sa.getHostCard()) ? yes() : null;
    }
}
