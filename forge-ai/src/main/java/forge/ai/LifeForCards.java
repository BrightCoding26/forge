package forge.ai;

import forge.game.ability.AbilityUtils;
import forge.game.ability.ApiType;
import forge.game.card.Card;
import forge.game.card.CardCollectionView;
import forge.game.cost.CostPart;
import forge.game.cost.CostPayLife;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;

/**
 * Cards for life (Necropotence, Castle Locthwain, Grim Tutor): not with the life that the next attack would take. The AI went
 * from seven to four life for three cards it never saw, with ten power on the other side and no blockers.
 */
final class LifeForCards {
    private static final int LARGE = 16;
    private static final int CAREFUL = 5;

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
        if (life >= ai.getLife()) {
            return true;
        }
        final CardCollectionView attackers = ai.getOpponents().getCreaturesInPlay();
        int most = 0;
        for (final Card c : attackers) {
            most += Math.max(0, c.getNetCombatDamage()) * (c.hasDoubleStrike() ? 2 : 1);
        }
        if (most < ai.getLife() - life - 2) {
            return false; // not even if nothing is blocked
        }
        if (attackers.size() + ai.getCreaturesInPlay().size() > LARGE) {
            return ai.getLife() - life <= CAREFUL; // too many creatures to play the next attack through each time
        }
        return !ComputerUtil.aiLifeInDanger(ai, true, 0) && ComputerUtil.aiLifeInDanger(ai, true, life);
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
