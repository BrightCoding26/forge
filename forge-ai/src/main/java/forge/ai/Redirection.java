package forge.ai;

import com.google.common.collect.Iterables;
import forge.game.GameEntity;
import forge.game.GameObject;
import forge.game.ability.ApiType;
import forge.game.card.Card;
import forge.game.card.CardCollection;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.spellability.SpellAbilityStackInstance;
import forge.game.zone.ZoneType;
import forge.util.IterableUtil;

import java.util.function.Predicate;

/**
 * "Change the target of target spell or ability with a single target" (Redirect Lightning, Untimely
 * Malfunction, Bolt Bend). Forge's AI had no answer at all to "which new target?", so it refused these
 * cards on every stack. The two questions are asked together here: a spell is only worth redirecting
 * when there is a better victim, and the choice made at resolution is the one the cast was made for.
 *
 * Draws nothing from the RNG: deciding must not move the rest of the game.
 */
public final class Redirection {
    /** What is saved and what the opponent loses instead, together worth at least this, are worth a card. */
    private static final int WORTH_SAVING = 240;

    private Redirection() {
    }

    /** Whether to cast {@code sa}, which changes the target of a spell or ability, at the top of the stack. */
    public static AiAbilityDecision consider(final Player ai, final SpellAbility sa) {
        final AiAbilityDecision no = new AiAbilityDecision(0, AiPlayDecision.AnotherTime);
        if (!sa.usesTargeting() || ai.getGame().getStack().isEmpty()) {
            return no;
        }
        final SpellAbility top = ComputerUtilAbility.getTopSpellAbilityOnStack(ai.getGame(), sa);
        if (top == null || top.getActivatingPlayer() == null || !top.getActivatingPlayer().isOpponentOf(ai)) {
            return no;
        }
        final SpellAbility aimed = aimedPart(top);
        if (aimed == null || aimed.getTargets().size() != 1 || !sa.canTargetSpellAbility(top)) {
            return no;
        }
        final GameObject better = betterTarget(ai, sa, aimed, null);
        if (better == null || !worthwhile(ai, aimed, better)) {
            return no;
        }
        sa.resetTargets();
        sa.getTargets().add(top);
        return new AiAbilityDecision(100, AiPlayDecision.WillPlay);
    }

    /** The part of a spell that has targets, or null. */
    private static SpellAbility aimedPart(final SpellAbility sa) {
        for (SpellAbility part = sa; part != null; part = part.getSubAbility()) {
            if (part.usesTargeting() && !part.getTargets().isEmpty()) {
                return part;
            }
        }
        return null;
    }

    /** Something of the AI's that matters is about to be hurt, or the opponent's own creature improved. */
    private static boolean worthwhile(final Player ai, final SpellAbility aimed, final GameObject better) {
        final GameObject victim = Iterables.getFirst(aimed.getTargets(), null);
        if (victim instanceof SpellAbility countered) {
            return aimed.getApi() == ApiType.Counter && ai.equals(countered.getActivatingPlayer())
                    && countered.getHostCard().getCMC() >= 3;
        }
        if (hurts(aimed)) {
            if (victim instanceof Card c) {
                // one card saved and one of theirs lost instead
                return ai.equals(c.getController()) && (c.isCommander()
                        || value(c) + (better instanceof Card instead ? value(instead) : 0) >= WORTH_SAVING);
            }
            return ai.equals(victim) && (aimed.getApi() != ApiType.DealDamage
                    || ComputerUtil.predictDamageFromSpell(aimed.getRootAbility(), ai) >= Math.min(4, ai.getLife()));
        }
        // a lasting gift for a creature of theirs: an Aura
        return victim instanceof Card c && c.getController().isOpponentOf(ai) && aimed.getApi() == ApiType.Attach
                && !aimed.isCurse();
    }

    private static int value(final Card c) {
        return c.isCreature() ? ComputerUtilCard.evaluateCreature(c) : 50 * Math.max(1, c.getCMC());
    }

    /** Whether the target of this is worse off for it. */
    private static boolean hurts(final SpellAbility sa) {
        final ApiType api = sa.getApi();
        if (api == null) {
            return false;
        }
        switch (api) {
        case Destroy, DealDamage, GainControl, Counter, Sacrifice, LoseLife, Discard, Mill, Tap, Debuff:
            return true;
        case ChangeZone:
            return ZoneType.listValueOf(sa.getParamOrDefault("Origin", "")).contains(ZoneType.Battlefield)
                    && !"Battlefield".equals(sa.getParam("Destination"));
        case Pump:
            return sa.isCurse() || sa.getParamOrDefault("NumDef", "").startsWith("-");
        case Attach:
            final String logic = sa.getHostCard().getSVar("AttachAILogic");
            return sa.isCurse() || "Curse".equals(logic) || "GainControl".equals(logic) || "CurseEffect".equals(logic);
        case PutCounter, Animate:
            return sa.isCurse();
        default:
            return false;
        }
    }

    /**
     * The target the AI wants instead, or null: for something harmful the best thing an opponent has (a creature the
     * damage kills before their face), for a gift the AI's best creature. A counterspell is sent after
     * {@code redirecting}, which has left the stack by the time it resolves.
     */
    static GameObject betterTarget(final Player ai, final SpellAbility redirecting, final SpellAbility aimed,
            final Predicate<GameObject> allowed) {
        if (aimed.getApi() == ApiType.Counter) {
            if (redirecting != null && aimed.canTargetSpellAbility(redirecting)
                    && (allowed == null || allowed.test(redirecting))) {
                return redirecting;
            }
            for (final SpellAbilityStackInstance si : ai.getGame().getStack()) {
                final SpellAbility other = si.getSpellAbility();
                if (!aimed.getTargets().contains(other) && aimed.canTargetSpellAbility(other)
                        && (allowed == null || allowed.test(other))) {
                    return other;
                }
            }
            return null;
        }
        final CardCollection cards = new CardCollection();
        Player face = null;
        final boolean harmful = hurts(aimed);
        for (final GameEntity e : aimed.getTargetRestrictions().getAllCandidates(aimed)) {
            if (aimed.getTargets().contains(e) || (allowed != null && !allowed.test(e))) {
                continue;
            }
            if (e instanceof Player p && harmful && p.isOpponentOf(ai)) {
                face = p;
            } else if (e instanceof Card c && c.getController().equals(ai) != harmful
                    && (harmful ? c.getController().isOpponentOf(ai) : c.isCreature())) {
                cards.add(c);
            }
        }
        if (harmful && aimed.getApi() == ApiType.DealDamage) {
            final CardCollection killed = new CardCollection(IterableUtil.filter(cards, c -> c.isCreature()
                    && ComputerUtilCombat.getDamageToKill(c, false) <= damageOf(aimed)));
            if (!killed.isEmpty()) {
                return ComputerUtilCard.getBestCreatureAI(killed);
            }
            return face; // or nothing: damage that kills nothing is not worth the card
        }
        if (cards.isEmpty()) {
            return face;
        }
        return ComputerUtilCard.getBestAI(cards);
    }

    private static int damageOf(final SpellAbility aimed) {
        return forge.game.ability.AbilityUtils.calculateAmount(aimed.getHostCard(), aimed.getParam("NumDmg"), aimed);
    }
}
