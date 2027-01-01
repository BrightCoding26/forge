package forge.ai;

import forge.game.ability.AbilityUtils;
import forge.game.card.Card;
import forge.game.card.CardCollection;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;

import java.util.Comparator;

/**
 * What "double its power" comes to. The game understands NumAtt$ Double by itself, and the AI looked the word up as if it were
 * a number of the card and got zero: Two-Handed Axe, Thrakkus the Butcher and some thirty others did nothing in its plans, in
 * attack and in defence.
 */
public final class Doubling {
    private Doubling() {
    }

    /** The value of NumAtt or NumDef of this pump for the card it is put on. */
    public static int amount(final SpellAbility sa, final String param, final Card on) {
        final int times = times(sa, param);
        if (times == 0 || on == null || !isOn(sa)) {
            return AbilityUtils.calculateAmount(sa.getHostCard(), sa.getParamOrDefault(param, ""), sa);
        }
        return Math.max(0, times * ("NumAtt".equals(param) ? on.getNetPower() : on.getNetToughness()));
    }

    /** The same before it has a target: for the creature that gains the most, or the one that the ability names. */
    public static int expected(final Player ai, final SpellAbility sa, final String param) {
        if (times(sa, param) == 0) {
            return AbilityUtils.calculateAmount(sa.getHostCard(), sa.getParamOrDefault(param, ""), sa);
        }
        final CardCollection list = new CardCollection();
        if (!sa.usesTargeting()) {
            list.addAll(AbilityUtils.getDefinedCards(sa.getHostCard(), sa.getParam("Defined"), sa));
        } else if (sa.getTargetCard() != null) {
            list.add(sa.getTargetCard());
        } else {
            for (final Card c : ai.getCreaturesInPlay()) {
                if (sa.canTarget(c)) {
                    list.add(c);
                }
            }
        }
        final Card most = list.stream().max(Comparator.comparingInt(Card::getNetPower).thenComparingInt(c -> -c.getId())).orElse(null);
        return amount(sa, param, most);
    }

    private static int times(final SpellAbility sa, final String param) {
        final String value = sa.getParamOrDefault(param, "");
        return "Double".equals(value) ? 1 : "Triple".equals(value) ? 2 : 0;
    }

    private static boolean isOn(final SpellAbility sa) {
        for (final Player p : sa.getHostCard().getGame().getPlayers()) {
            if (AiController.fixesCastVetoes(p)) {
                return true;
            }
        }
        return false;
    }
}
