package forge.ai;

import forge.game.ability.ApiType;
import forge.game.card.Card;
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
        return null;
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
