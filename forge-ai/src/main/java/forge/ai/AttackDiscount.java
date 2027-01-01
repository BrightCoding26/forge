package forge.ai;

import forge.game.card.Card;
import forge.game.card.CardCollectionView;
import forge.game.combat.Combat;
import forge.game.keyword.Keyword;
import forge.game.phase.PhaseHandler;
import forge.game.phase.PhaseType;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.staticability.StaticAbility;
import forge.game.staticability.StaticAbilityMode;
import forge.game.zone.ZoneType;

/**
 * Embercleave: flash, and one mana cheaper for each attacking creature. The AI spent its mana before combat and then could
 * not pay for it, or paid all six in its first main phase: in 384 games it was cast during an attack once. Now the mana is
 * kept when the attack will make it cheap enough, it is cast once the blocks are known, and the attacker that gains most
 * by it wears it.
 */
public final class AttackDiscount {
    private AttackDiscount() {
    }

    public static boolean has(final Card card) {
        if (!card.isEquipment() || !card.hasKeyword(Keyword.FLASH)) {
            return false;
        }
        for (final StaticAbility st : card.getStaticAbilities()) {
            if (st.checkMode(StaticAbilityMode.ReduceCost) && "Card.Self".equals(st.getParam("ValidCard"))
                    && card.getSVar(st.getParamOrDefault("Amount", "")).contains(".attacking")) {
                return true;
            }
        }
        return false;
    }

    /** Whether this play would take the mana that such a card in hand needs during the attack of this turn. */
    static boolean needsTheManaOf(final Player ai, final SpellAbility sa, final int price) {
        final PhaseHandler ph = ai.getGame().getPhaseHandler();
        if (price <= 0 || !ph.isPlayerTurn(ai) || ph.getPhase().isBefore(PhaseType.MAIN1) || !ph.getPhase().isBefore(PhaseType.COMBAT_DECLARE_BLOCKERS)) {
            return false;
        }
        for (final Card card : ai.getCardsIn(ZoneType.Hand)) {
            if (card.equals(sa.getHostCard()) || !has(card)) {
                continue;
            }
            final int cost = priceInCombat(ai, card);
            final int mana = ComputerUtilMana.getAvailableManaEstimate(ai, true);
            if (cost > 0 && cost <= mana && mana - price < cost) {
                return true;
            }
        }
        return false;
    }

    /** What it costs with the creatures that attack this turn, or are about to. 0: nobody worth it attacks. */
    private static int priceInCombat(final Player ai, final Card card) {
        final CardCollectionView attackers = attackers(ai);
        if (attackers == null || attackers.isEmpty() || !attackers.anyMatch(c -> c.getNetCombatDamage() >= 2)) {
            return 0;
        }
        final int coloured = card.getManaCost().getCMC() - card.getManaCost().getGenericCost();
        return Math.max(coloured, card.getCMC() - attackers.size());
    }

    private static CardCollectionView attackers(final Player ai) {
        final Combat combat = ai.getGame().getPhaseHandler().inCombat() ? ai.getGame().getCombat() : null;
        final Combat used = combat != null && !combat.getAttackers().isEmpty() ? combat : (forge.ai.PlayerControllerAi.own(ai.getController())).getAi().getPredictedCombat();
        return used == null ? null : used.getAttackers();
    }

    /** Whether now is the moment to cast it. Null: no creature is going to attack, the usual rules decide. */
    public static Boolean isMoment(final Player ai, final Card card) {
        final PhaseHandler ph = ai.getGame().getPhaseHandler();
        if (!ph.isPlayerTurn(ai) || !ai.getGame().getStack().isEmpty()) {
            return null;
        }
        if (ph.is(PhaseType.COMBAT_DECLARE_BLOCKERS)) {
            return ai.getGame().getCombat() != null && wearer(ai, null) != null ? Boolean.TRUE : null;
        }
        return ph.getPhase().isBefore(PhaseType.MAIN1) || ph.getPhase().isBefore(PhaseType.COMBAT_DECLARE_BLOCKERS) && priceInCombat(ai, card) > 0 ? Boolean.FALSE : null;
    }

    /** The attacker that gains most by +1/+1, double strike and trample, once the blocks are known. */
    public static Card wearer(final Player ai, final SpellAbility attach) {
        final Combat combat = ai.getGame().getCombat();
        if (combat == null || !ai.getGame().getPhaseHandler().is(PhaseType.COMBAT_DECLARE_BLOCKERS, ai)) {
            return null;
        }
        Card best = null;
        int most = 2;
        for (final Card c : combat.getAttackers()) {
            if (!c.getController().equals(ai) || attach != null && !attach.canTarget(c)) {
                continue;
            }
            final int gain = gain(combat, c);
            if (gain > most) {
                most = gain;
                best = c;
            }
        }
        return best;
    }

    private static int gain(final Combat combat, final Card c) {
        final int power = Math.max(0, c.getNetCombatDamage());
        final int strikes = c.hasDoubleStrike() ? 2 : 1;
        final int after = 2 * (power + 1);
        if (!combat.isBlocked(c)) {
            return after - strikes * power;
        }
        int toughness = 0;
        int theirPower = 0;
        int worth = 0;
        for (final Card b : combat.getBlockers(c)) {
            toughness += Math.max(0, b.getLethalDamage());
            theirPower += Math.max(0, b.getNetCombatDamage());
            worth += ComputerUtilCard.evaluateCreature(b);
        }
        int gain = Math.max(0, after - toughness) - (c.hasKeyword(Keyword.TRAMPLE) ? Math.max(0, strikes * power - toughness) : 0);
        if (strikes * power < toughness && after >= toughness) {
            gain += worth / 50; // now it wins the fight
        }
        if (theirPower >= c.getLethalDamage() && (power + 1 >= toughness || theirPower < c.getLethalDamage() + 1)) {
            gain += ComputerUtilCard.evaluateCreature(c) / 50; // and lives
        }
        return gain;
    }
}
