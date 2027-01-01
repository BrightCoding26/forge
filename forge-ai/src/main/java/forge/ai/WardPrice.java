package forge.ai;

import java.util.HashSet;
import java.util.Set;
import java.util.function.Supplier;

import forge.game.GameObject;
import forge.game.card.Card;
import forge.game.cost.Cost;
import forge.game.keyword.Keyword;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.spellability.TargetChoices;

/**
 * Ward: "whenever this becomes the target of a spell or ability an opponent controls, counter it unless that player pays". The
 * AI aimed at the best creature, found that it could not pay for its ward as well, and did not cast the spell at all; a
 * trigger (Reflector Mage) was aimed there and countered. Now it looks for the next best target first.
 */
final class WardPrice {
    private WardPrice() {
    }

    /**
     * Asks {@code decide} again without the targets whose ward the AI can't pay for; the first answer stands when there is
     * nothing else to aim at.
     *
     * @param willing whether an answer is a yes
     */
    static <T> T withoutDearTargets(final Player ai, final SpellAbility sa, final Supplier<T> decide, final java.util.function.Predicate<T> willing) {
        final T first = decide.get();
        if (!willing.test(first) || !AiController.fixesCastVetoes(ai)) {
            return first;
        }
        Set<GameObject> dear = tooDear(ai, sa);
        if (dear.isEmpty()) {
            return first;
        }
        final SpellAbility root = sa.getRootAbility();
        final Set<GameObject> avoided = new HashSet<>();
        try {
            root.setAvoidedTargets(avoided);
            for (int i = 0; i < 4 && !dear.isEmpty(); i++) {
                avoided.addAll(dear);
                sa.resetTargets();
                final T next = decide.get();
                if (!willing.test(next) || !root.isTargetNumberValid() || sa.getAllTargetChoices().stream().allMatch(t -> t.isEmpty())) {
                    break;
                }
                dear = tooDear(ai, sa);
                if (dear.isEmpty()) {
                    if (!sa.isTrigger() && worth(avoided) * 3 > worthOfTargets(sa) * 5 && affordsNextTurn(ai, sa, avoided)) {
                        break; // the removal is for the dragon, and next turn there is the mana for it
                    }
                    if (AiController.DEBUG_CAST_AI) {
                        System.out.println("CastAiDebug: " + sa.getHostCard().getName() + " is not aimed at " + avoided + ", whose ward is too dear, but at " + sa.getAllTargetChoices());
                    }
                    return next;
                }
            }
        } finally {
            avoided.clear(); // a copy of the ability may still hold it
            root.setAvoidedTargets(null);
        }
        sa.resetTargets();
        return decide.get();
    }

    private static int worth(final Iterable<? extends GameObject> objects) {
        int most = 0;
        for (final GameObject o : objects) {
            most = o instanceof Card c ? Math.max(most, Trade.value(c)) : most;
        }
        return most;
    }

    private static int worthOfTargets(final SpellAbility sa) {
        int most = 0;
        for (final TargetChoices targets : sa.getAllTargetChoices()) {
            most = Math.max(most, worth(targets.getTargetCards()));
        }
        return most;
    }

    private static boolean affordsNextTurn(final Player ai, final SpellAbility sa, final Set<GameObject> avoided) {
        final int mana = ComputerUtilMana.getAvailableManaEstimate(ai, false) + 1;
        final int price = sa.getPayCosts().getTotalMana() == null ? 0 : sa.getPayCosts().getTotalMana().getCMC();
        for (final GameObject o : avoided) {
            final Cost ward = o instanceof Card c ? c.hasKeyword(Keyword.WARD) ? ComputerUtilCard.getTotalWardCost(c) : ComputerUtilCost.targetingTax(c, ai) : null;
            if (ward != null && ward.hasManaCost() && ward.hasOnlySpecificCostType(forge.game.cost.CostPartMana.class) && price + ward.getTotalMana().getCMC() <= mana) {
                return true;
            }
        }
        return false;
    }

    /** The targets with a ward, if it is the ward that makes the spell too expensive. */
    private static Set<GameObject> tooDear(final Player ai, final SpellAbility sa) {
        final Set<GameObject> dear = new HashSet<>();
        int mana = -1;
        for (final TargetChoices targets : sa.getAllTargetChoices()) {
            for (final Card c : targets.getTargetCards()) {
                if (!c.isInPlay() || !c.getController().isOpponentOf(ai)) {
                    continue;
                }
                final Cost ward = c.hasKeyword(Keyword.WARD) ? ComputerUtilCard.getTotalWardCost(c) : ComputerUtilCost.targetingTax(c, ai);
                if (ward == null) {
                    continue;
                }
                if (!new SpellAbilityAi() { }.willPayCosts(ai, sa, ward, sa.getHostCard())) {
                    dear.add(c);
                } else if (ward.hasManaCost()) {
                    if (mana < 0) {
                        mana = ComputerUtilMana.getAvailableManaEstimate(ai, true);
                        if (!sa.isTrigger() && sa.getPayCosts().getTotalMana() != null) {
                            final Integer x = sa.getXManaCostPaid();
                            mana -= sa.getPayCosts().getTotalMana().getCMC() + (x == null ? 0 : x);
                        }
                    }
                    if (ward.getTotalMana().getCMC() > mana) {
                        dear.add(c);
                    }
                }
            }
        }
        return dear;
    }
}
