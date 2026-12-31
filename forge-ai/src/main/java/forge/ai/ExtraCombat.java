package forge.ai;

import forge.game.ability.AbilityUtils;
import forge.game.ability.ApiType;
import forge.game.card.Card;
import forge.game.card.CardCollection;
import forge.game.card.CardLists;
import forge.game.card.CardPredicates;
import forge.game.combat.CombatUtil;
import forge.game.phase.PhaseHandler;
import forge.game.phase.PhaseType;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;

/**
 * Relentless Assault, Seize the Day, Aggravated Assault, Great Train Heist: untap creatures and attack again. There was no
 * AI for the extra combat phase, so all of them were refused every time. They are for after the first attack, when
 * the creatures that come back up can do enough damage once more.
 */
final class ExtraCombat {
    private ExtraCombat() {
    }

    static boolean gives(final SpellAbility root) {
        if (root.getApi() != ApiType.UntapAll && root.getApi() != ApiType.Untap && root.getApi() != ApiType.AddPhase) {
            return false;
        }
        return !root.isTrigger() && phase(root) != null;
    }

    private static SpellAbility phase(final SpellAbility root) {
        for (SpellAbility sa = root; sa != null; sa = sa.getSubAbility()) {
            if (sa.getApi() == ApiType.AddPhase && "Combat".equals(sa.getParam("ExtraPhase"))) {
                return sa;
            }
        }
        return null;
    }

    static AiAbilityDecision judge(final Player ai, final SpellAbility sa) {
        final PhaseHandler ph = ai.getGame().getPhaseHandler();
        final SpellAbility extra = phase(sa);
        final boolean duringCombat = !extra.getParamOrDefault("ConditionPhases", "").startsWith("Main");
        // the attack it repeats is over: in the main phase after it, or in its last step when it has to be cast in combat
        if (!ph.is(duringCombat ? PhaseType.COMBAT_END : PhaseType.MAIN2, ai) || !ai.getGame().getStack().isEmpty()) {
            return new AiAbilityDecision(0, AiPlayDecision.AnotherTime);
        }
        final Player opp = AiAttackController.choosePreferredDefenderPlayer(ai);
        CardCollection attackers = CardLists.filter(ai.getCreaturesInPlay(), c -> c.getNetCombatDamage() > 0 && !c.hasSickness());
        if (sa.getApi() == ApiType.UntapAll) {
            attackers = CardLists.filter(attackers, c -> c.isUntapped()
                    || c.isValid(sa.getParamOrDefault("ValidCards", "Creature").split(","), ai, sa.getHostCard(), sa));
        } else if (sa.usesTargeting()) {
            sa.resetTargets();
            CardLists.sortByPowerDesc(attackers);
            final Card best = attackers.stream().filter(c -> c.isTapped() && sa.canTarget(c)).findFirst().orElse(null);
            if (best == null) {
                return new AiAbilityDecision(0, AiPlayDecision.TargetingFailed);
            }
            sa.getTargets().add(best);
            attackers = CardLists.filter(attackers, c -> c == best || c.isUntapped());
        } else {
            attackers = CardLists.filter(attackers, c -> c.isUntapped() || c.getDamageHistory().getCreatureAttacksThisTurn() > 0);
        }
        final int times = Math.max(1, AbilityUtils.calculateAmount(sa.getHostCard(), extra.getParamOrDefault("NumPhases", "1"), extra));
        final int damage = times * damageThrough(attackers, opp);
        final boolean enough = opp.canLoseLife() && (damage >= opp.getLife() || damage >= Math.max(4, opp.getLife() / 4));
        return enough ? new AiAbilityDecision(100, AiPlayDecision.WillPlay) : new AiAbilityDecision(0, AiPlayDecision.CantPlayAi);
    }

    /** What gets past the blockers when each of them stops the strongest attacker it can. */
    private static int damageThrough(final CardCollection attackers, final Player opp) {
        final CardCollection blockers = CardLists.filter(opp.getCreaturesInPlay(), CardPredicates.UNTAPPED);
        CardLists.sortByPowerDesc(attackers);
        int damage = 0;
        for (final Card attacker : attackers) {
            final Card blocker = blockers.stream().filter(b -> CombatUtil.canBlock(attacker, b)).findFirst().orElse(null);
            if (blocker == null) {
                damage += attacker.getNetCombatDamage() * (attacker.hasDoubleStrike() ? 2 : 1);
            } else {
                blockers.remove(blocker);
            }
        }
        return damage;
    }
}
