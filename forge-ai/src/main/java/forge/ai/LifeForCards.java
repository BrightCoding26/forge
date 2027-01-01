package forge.ai;

import forge.game.ability.AbilityUtils;
import forge.game.ability.ApiType;
import forge.game.cost.CostPart;
import forge.game.cost.CostPayLife;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;

/**
 * Cards for life (Necropotence, Castle Locthwain, Grim Tutor): not with the life that the next attack would take. The AI went
 * from seven to four life for three cards it never saw, with ten power on the other side and no blockers.
 */
final class LifeForCards {
    private LifeForCards() {
    }

    static boolean isTooDear(final Player ai, final SpellAbility sa) {
        if (!getsCards(sa) || !ai.canLoseLife() || ai.cantLoseForZeroOrLessLife()) {
            return false;
        }
        final int life = lifeFor(sa);
        if (life <= 0) {
            return false;
        }
        return life >= ai.getLife() || !ComputerUtil.aiLifeInDanger(ai, true, 0) && ComputerUtil.aiLifeInDanger(ai, true, life);
    }

    private static boolean getsCards(final SpellAbility sa) {
        return sa.getApi() == ApiType.Draw || sa.getApi() == ApiType.Dig
                || sa.getApi() == ApiType.ChangeZone && "Library".equals(sa.getParam("Origin")) && !"Battlefield".equals(sa.getParam("Destination"));
    }

    private static int lifeFor(final SpellAbility sa) {
        int life = 0;
        if (sa.getPayCosts() != null) {
            for (final CostPart part : sa.getPayCosts().getCostParts()) {
                if (part instanceof CostPayLife) {
                    life += part.getAbilityAmount(sa);
                }
            }
        }
        for (SpellAbility part = sa.getSubAbility(); part != null; part = part.getSubAbility()) {
            if (part.getApi() == ApiType.LoseLife && !part.usesTargeting() && "You".equals(part.getParamOrDefault("Defined", "You"))) {
                final String amount = part.getParamOrDefault("LifeAmount", "0");
                life += AbilityUtils.calculateAmount(sa.getHostCard(), amount, part);
                if (sa.getApi() == ApiType.Draw && part.getSVar(amount).contains("Hand")) {
                    life += AbilityUtils.calculateAmount(sa.getHostCard(), sa.getParamOrDefault("NumCards", "1"), sa); // the new card counts too
                }
            }
        }
        return life;
    }
}
