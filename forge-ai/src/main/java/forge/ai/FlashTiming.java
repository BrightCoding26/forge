package forge.ai;

import java.util.EnumSet;
import java.util.Set;

import forge.game.Game;
import forge.game.ability.ApiType;
import forge.game.card.Card;
import forge.game.phase.PhaseHandler;
import forge.game.phase.PhaseType;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.trigger.Trigger;
import forge.game.zone.ZoneType;

/**
 * When a creature with flash comes down that does something on entering. "Has an entering ability" used to mean "as soon as
 * it can be paid", so Frilled Mystic, which counters a spell, was cast in the AI's own main phase in all of 16 games, with no
 * spell to counter, and Resolute Reinforcements showed its two Soldiers a turn before they could attack.
 */
public final class FlashTiming {
    /** What loses nothing when it happens at the end of the opponent's turn, and has nothing to do with the AI's own attack. */
    private static final Set<ApiType> QUIET = EnumSet.of(ApiType.Token, ApiType.Draw, ApiType.Dig, ApiType.Scry, ApiType.Surveil, ApiType.GainLife);
    /** A spell of this mana value is worth a card that could also wait for the next one. */
    private static final int WORTH_COUNTERING = 3;

    private FlashTiming() {
    }

    /** Whether the creature belongs to the opponent's turn. Then {@link #isMoment} says when in it. */
    public static boolean waits(final Player ai, final Card card) {
        return AiController.fixesCastVetoes(ai) && !card.hasKeyword("Haste") && !card.hasSVar("PlayMain1") && (countersASpell(card) != null || isQuiet(card));
    }

    public static boolean isMoment(final Player ai, final Card card) {
        final Game game = ai.getGame();
        final SpellAbility counter = countersASpell(card);
        if (counter != null && !game.getStack().isEmpty()) {
            return isWorthCountering(ai, counter, card, game.getStack().peekAbility());
        }
        final PhaseHandler ph = game.getPhaseHandler();
        if (!game.getStack().isEmpty() || !ph.is(PhaseType.END_OF_TURN) || !ph.isPlayerNextTurn(ai)) {
            return false;
        }
        // nothing to counter this turn: a body worth its mana comes down all the same, and any body when the hand is full of better uses
        return counter == null || LostTrigger.isGoodBody(card) || ai.getLandsInPlay().size() >= card.getCMC() + 2
                || ai.getCardsIn(ZoneType.Hand).size() >= ai.getMaxHandSize();
    }

    private static boolean isWorthCountering(final Player ai, final SpellAbility counter, final Card card, final SpellAbility top) {
        if (top == null || !top.isSpell() || top.getActivatingPlayer() == null || !top.getActivatingPlayer().isOpponentOf(ai)) {
            return false;
        }
        counter.setActivatingPlayer(ai);
        if (!top.isCounterableBy(counter) || !counter.canTargetSpellAbility(top) || PlayRelevance.isBait(ai, top)) {
            return false;
        }
        final Card spell = top.getHostCard();
        if (spell.getCMC() + (spell.getManaCost().countX() > 0 ? WORTH_COUNTERING : 0) >= Math.min(WORTH_COUNTERING, card.getCMC() - 1)) {
            return true;
        }
        for (final Card target : top.getTargets().getTargetCards()) {
            if (target.getController().equals(ai) && (target.isCommander() || target.getCMC() >= WORTH_COUNTERING)) {
                return true;
            }
        }
        return false;
    }

    /** The entering ability that counters a spell. One that is for abilities only (Tishana's Tidebinder) is judged elsewhere. */
    private static SpellAbility countersASpell(final Card card) {
        for (final Trigger t : card.getTriggers()) {
            final SpellAbility sa = onEntering(t);
            if (sa != null && sa.getApi() == ApiType.Counter && sa.getParamOrDefault("TargetType", "").contains("Spell")) {
                return sa;
            }
        }
        return null;
    }

    private static boolean isQuiet(final Card card) {
        boolean quiet = false;
        for (final Trigger t : card.getTriggers()) {
            final SpellAbility sa = onEntering(t);
            if (sa == null) {
                continue;
            }
            // Captain America: "gain indestructible until end of turn" answers a removal spell or an attack
            final boolean shields = sa.getApi() == ApiType.PumpAll && sa.getParamOrDefault("KW", "").contains("Indestructible") && !sa.hasParam("NumAtt");
            if (sa.usesTargeting() || !QUIET.contains(sa.getApi()) && !shields) {
                return false;
            }
            quiet = true;
        }
        return quiet;
    }

    private static SpellAbility onEntering(final Trigger t) {
        return "Battlefield".equals(t.getParam("Destination")) && t.getParamOrDefault("ValidCard", "").contains("Self") ? t.ensureAbility() : null;
    }
}
