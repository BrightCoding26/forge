package forge.ai;

import forge.game.ability.AbilityUtils;
import forge.game.ability.ApiType;
import forge.game.card.Card;
import forge.game.card.CardLists;
import forge.game.combat.Combat;
import forge.game.keyword.Keyword;
import forge.game.phase.PhaseHandler;
import forge.game.phase.PhaseType;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.zone.ZoneType;

import static forge.ai.TaughtCards.no;
import static forge.ai.TaughtCards.ownMain;
import static forge.ai.TaughtCards.yes;

/**
 * Cards that stayed in hand to the end of lost games, with the mana for them on the table. Found by counting, in 3,456 games,
 * the turns in which the AI could pay for a card and turned it down. Like {@link TaughtCards}: null means "no opinion", and
 * nothing here may draw from the RNG.
 */
public final class Overlooked {
    private Overlooked() {
    }

    static AiAbilityDecision spell(final Player ai, final SpellAbility sa) {
        if (sa.getApi() == ApiType.DealDamage && burnsForXAndMakesACreature(sa)) {
            return burnForX(ai, sa);
        }
        if (sa.getApi() == ApiType.ChangeZoneAll && "Settle the Wreckage".equals(sa.getHostCard().getName())) {
            return settle(ai, sa);
        }
        if (sa.getApi() == ApiType.Sacrifice && tradesLandsForMore(sa)) {
            return landsForMore(ai, sa);
        }
        if (sa.getApi() == ApiType.Token && "X".equals(sa.getParam("TokenAmount")) && sa.costHasManaX() && sa.getHostCard().isInstant()
                && !sa.usesTargeting() && "Count$xPaid".equals(sa.getSVar("X"))) {
            return crowd(ai, sa);
        }
        return null;
    }

    /** Roiling Regrowth, Entish Restoration, Planar Engineering: "sacrifice a land, search for two basic lands". */
    private static boolean tradesLandsForMore(final SpellAbility sa) {
        final SpellAbility search = sa.getSubAbility();
        return "You".equals(sa.getParam("Defined")) && "Land".equals(sa.getParam("SacValid")) && !sa.hasParam("Optional") && search != null
                && search.getApi() == ApiType.ChangeZone && "Library".equals(search.getParam("Origin")) && "Battlefield".equals(search.getParam("Destination"));
    }

    /**
     * The AI waited for a tapped basic land to give up, and so, with just enough lands for the spell, never cast it. The lands
     * that pay for it are tapped by the time one of them has to go.
     */
    private static AiAbilityDecision landsForMore(final Player ai, final SpellAbility sa) {
        final PhaseHandler ph = ai.getGame().getPhaseHandler();
        final Card host = sa.getHostCard();
        final SpellAbility search = sa.getSubAbility();
        final int given = AbilityUtils.calculateAmount(host, sa.getParamOrDefault("Amount", "1"), sa);
        final int found = Math.min(AbilityUtils.calculateAmount(host, search.getParamOrDefault("ChangeNum", "1"), search),
                CardLists.getValidCards(ai.getCardsIn(ZoneType.Library), search.getParamOrDefault("ChangeType", "Land"), ai, host, sa).size());
        final int lands = ai.getLandsInPlay().size();
        if (found <= given || lands < given) {
            return no(AiPlayDecision.AnotherTime);
        }
        final boolean landfall = ai.getCardsIn(ZoneType.Battlefield).anyMatch(c -> c.getTriggers().anyMatch(
                t -> t.getParamOrDefault("TriggerDescription", "").startsWith("Landfall")));
        if (!landfall && lands >= 8 || !ai.getGame().getStack().isEmpty()) {
            return no(AiPlayDecision.AnotherTime);
        }
        final boolean now = ph.is(PhaseType.MAIN2, ai) || landfall && ph.is(PhaseType.MAIN1, ai)
                || host.isInstant() && ph.is(PhaseType.END_OF_TURN) && !ph.isPlayerTurn(ai);
        return now ? yes() : no(AiPlayDecision.AnotherTime);
    }

    /**
     * March of the Multitudes, Secure the Wastes: best in the opponent's end step, but the AI hardly ever has mana left by then.
     * A whole turn's mana for a crowd in its own second main phase beats holding the card.
     */
    private static AiAbilityDecision crowd(final Player ai, final SpellAbility sa) {
        if (!ai.getGame().getPhaseHandler().is(PhaseType.MAIN2, ai) || !ai.getGame().getStack().isEmpty()) {
            return null;
        }
        return ComputerUtilCost.setMaxXValue(sa, ai, false) >= (heldTooLong(ai, sa.getHostCard(), 6) ? 3 : 4) ? yes() : null;
    }

    /** Explore without a land in hand still draws a card for two mana. */
    static boolean drawsAnyway(final Player ai, final Card card) {
        if (!AiController.fixesCastVetoes(ai) || !("Explore".equals(card.getName()) || "Escape to the Wilds".equals(card.getName()))) {
            return false;
        }
        return ai.getGame().getPhaseHandler().is(PhaseType.MAIN2, ai) && ai.getLandsInPlay().size() >= card.getCMC() + 1;
    }

    /** A creature has been in hand for so long that its moment is not worth more waiting. */
    public static boolean heldTooLong(final Player ai, final Card card, final int turns) {
        final PhaseHandler ph = ai.getGame().getPhaseHandler();
        if (AiController.DEBUG_CAST_AI && ph.is(PhaseType.MAIN2, ai)) {
            System.out.println("CastAiDebug: HELD " + card.getName() + " zone " + card.getZone() + " turn " + ph.getTurn() + " since " + card.getTurnInZone() + " lands " + ai.getLandsInPlay().size() + " cmc " + card.getCMC());
        }
        return AiController.fixesCastVetoes(ai) && card.isInZone(ZoneType.Hand) && ph.is(PhaseType.MAIN2, ai) && ai.getGame().getStack().isEmpty()
                && ph.getTurn() - card.getTurnInZone() >= turns && ai.getLandsInPlay().size() > card.getCMC();
    }

    /** Choco-Comet: "X damage to any target. Create a 2/2 Bird." */
    private static boolean burnsForXAndMakesACreature(final SpellAbility sa) {
        return sa.costHasManaX() && sa.usesTargeting() && sa.getTargetRestrictions().canTgtPlayer() && sa.getSubAbility() != null
                && sa.getSubAbility().getApi() == ApiType.Token && "X".equals(sa.getParam("NumDmg")) && "Count$xPaid".equals(sa.getSVar("X"))
                && sa.getSubAbility().getParamOrDefault("TokenOwner", "You").equals("You");
    }

    private static AiAbilityDecision burnForX(final Player ai, final SpellAbility sa) {
        if (!ownMain(ai) || !ai.getGame().getStack().isEmpty()) {
            return no(AiPlayDecision.AnotherTime);
        }
        sa.resetTargets();
        final int x = ComputerUtilCost.setMaxXValue(sa, ai, false);
        if (x < 1) {
            return no(AiPlayDecision.CantAffordX);
        }
        for (final Player p : ai.getOpponents()) {
            if (p.getLife() <= x && sa.canTarget(p) && p.canLoseLife()) {
                sa.getTargets().add(p);
                return yes();
            }
        }
        Card best = null;
        int most = 0;
        for (final Card c : ai.getOpponents().getCardsIn(ZoneType.Battlefield)) {
            final boolean dies = c.isPlaneswalker() ? c.getCurrentLoyalty() <= x : c.isCreature() && LooseEnds.dies(c, x, sa.getHostCard());
            if (dies && sa.canTarget(c) && Trade.value(c) > most) {
                most = Trade.value(c);
                best = c;
            }
        }
        final boolean late = ai.getLandsInPlay().size() >= 6;
        if (best != null && (most >= 120 || late)) {
            sa.getTargets().add(best);
            sa.setXManaCostPaid(Math.min(x, Math.max(1, best.isPlaneswalker() ? best.getCurrentLoyalty() : best.getLethalDamage())));
            return yes();
        }
        final Player face = ai.getWeakestOpponent();
        if (late && x >= 4 && ai.getGame().getPhaseHandler().is(PhaseType.MAIN2, ai) && sa.canTarget(face)) {
            sa.getTargets().add(face);
            return yes();
        }
        return no(AiPlayDecision.AnotherTime);
    }

    /** "Exile all attacking creatures target player controls", and lands for them: for an attack that hurts. */
    private static AiAbilityDecision settle(final Player ai, final SpellAbility sa) {
        final PhaseHandler ph = ai.getGame().getPhaseHandler();
        final Combat combat = ai.getGame().getCombat();
        if (combat == null || ph.isPlayerTurn(ai) || !ph.is(PhaseType.COMBAT_DECLARE_ATTACKERS) || !ai.getGame().getStack().isEmpty() || !sa.canTarget(ph.getPlayerTurn())) {
            return no(AiPlayDecision.WaitForCombat);
        }
        int taken = 0;
        int attackers = 0;
        for (final Card c : combat.getAttackersOf(ai)) {
            taken += Trade.value(c);
            attackers += c.hasKeyword(Keyword.DEFENDER) ? 0 : 1;
        }
        if (taken < (attackers >= 2 ? 250 : 290) && !ComputerUtilCombat.lifeInDanger(ai, combat)) {
            return no(AiPlayDecision.AnotherTime);
        }
        sa.resetTargets();
        sa.getTargets().add(ph.getPlayerTurn());
        return yes();
    }
}
