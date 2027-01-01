package forge.ai;

import forge.game.ability.ApiType;
import forge.game.card.Card;
import forge.game.card.CardCollection;
import forge.game.combat.Combat;
import forge.game.combat.CombatUtil;
import forge.game.cost.Cost;
import forge.game.GameEntity;
import forge.game.keyword.Keyword;
import forge.game.phase.PhaseHandler;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.trigger.Trigger;
import forge.game.trigger.TriggerType;
import forge.game.zone.ZoneType;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The mana creatures that stay out of an attack because their mana is needed after it.
 *
 * The AI casts its creatures after combat, and it attacked with Llanowar Elves for one damage first: on turn three, with
 * two lands and the Elves, the creature for three in its hand then had to wait for the next turn, and often for the one
 * after that.
 */
final class ManaAtHome {
    private ManaAtHome() {
    }

    /** Takes the mana creatures out of the attack whose mana is worth more than their damage. */
    static void keep(final Player ai, final Combat combat, final Set<Integer> turnedDown) {
        final PhaseHandler ph = ai.getGame().getPhaseHandler();
        if (!ph.isPlayerTurn(ai)) {
            return;
        }
        final List<Card> makers = new ArrayList<>();
        int damage = 0;
        for (final Card c : combat.getAttackers()) {
            if (!c.getController().equals(ai)) {
                continue;
            }
            damage += c.getNetCombatDamage();
            if (!c.isLand() && !c.isTapped() && !c.hasKeyword(Keyword.VIGILANCE) && c.getNetCombatDamage() <= 3 && !hasAttackTrigger(c) && manaOf(c, ai) > 0) {
                makers.add(c);
            }
        }
        if (makers.isEmpty()) {
            return;
        }
        for (final Player opp : ai.getOpponents()) {
            if (damage >= opp.getLife()) {
                return; // every point may be needed
            }
        }
        // what attacks doesn't count as a source of mana, so ask without them
        final Map<Card, GameEntity> attack = new LinkedHashMap<>();
        for (final Card c : makers) {
            attack.put(c, combat.getDefenderByAttacker(c));
            combat.removeFromCombat(c);
        }
        final List<SpellAbility> plays = new ArrayList<>();
        final List<Card> kept = new ArrayList<>();
        try {
            kept.addAll(needed(ai, makers, turnedDown, plays));
        } finally {
            for (final Map.Entry<Card, GameEntity> e : attack.entrySet()) {
                if (!kept.contains(e.getKey())) {
                    combat.addAttacker(e.getKey(), e.getValue());
                }
            }
        }
        for (final Card c : kept) {
            if (!CombatUtil.validateAttackers(combat)) {
                combat.addAttacker(c, attack.get(c)); // it has to attack
            } else if (AiController.DEBUG_CAST_AI) {
                System.out.println("CastAiDebug: T" + ph.getTurn() + " " + ph.getPhase() + " " + ai.getName() + " keeps " + c.getName() + " home for its mana: " + plays);
            }
        }
    }

    /** Those of them whose mana buys more than they would deal damage. */
    private static List<Card> needed(final Player ai, final List<Card> makers, final Set<Integer> turnedDown, final List<SpellAbility> plays) {
        for (final Card host : CardCollection.combine(ai.getCardsIn(ZoneType.Hand), ai.getCardsIn(ZoneType.Command))) {
            if (turnedDown.contains(host.getId())) {
                continue;
            }
            for (final SpellAbility sa : host.getSpellAbilities()) { // not what may be cast now: nothing may, in combat
                sa.setActivatingPlayer(ai);
                if (TurnPlan.isPermanentInHand(ai, sa) && ComputerUtilCost.canPayCost(sa, ai, false)) {
                    plays.add(sa);
                    break;
                }
            }
        }
        if (plays.isEmpty()) {
            return List.of();
        }
        makers.sort(Comparator.comparingInt(Card::getNetCombatDamage).thenComparingInt((Card c) -> -manaOf(c, ai)).thenComparingInt(Card::getId));
        int mana = ComputerUtilMana.getAvailableManaEstimate(ai, true);
        for (final Card c : makers) {
            mana -= manaOf(c, ai);
        }
        final int without = TurnPlan.mostMana(ai, plays, Math.max(0, mana));
        int keep = 0;
        int best = 0;
        int given = 0;
        for (int i = 0; i < makers.size(); i++) {
            mana += manaOf(makers.get(i), ai);
            given += makers.get(i).getNetCombatDamage();
            final int gain = TurnPlan.mostMana(ai, plays, Math.max(0, mana)) - without;
            if (gain > 0 && gain - given >= 0 && (keep == 0 || gain - given > best)) {
                keep = i + 1;
                best = gain - given;
            }
        }
        return makers.subList(0, keep);
    }

    /** The mana it makes by tapping, at no other cost. */
    private static int manaOf(final Card c, final Player ai) {
        int most = 0;
        for (final SpellAbility ma : c.getManaAbilities()) {
            final Cost cost = ma.getPayCosts();
            if (ma.getApi() != ApiType.Mana || cost == null || !cost.hasOnlySpecificCostType(forge.game.cost.CostTap.class)) {
                continue;
            }
            ma.setActivatingPlayer(ai);
            if (ma.canPlay()) {
                most = Math.max(most, ma.amountOfManaGenerated(true));
            }
        }
        return most;
    }

    /** Attacking with it does more than damage. */
    private static boolean hasAttackTrigger(final Card c) {
        for (final Trigger t : c.getTriggers()) {
            final TriggerType mode = t.getMode();
            if (mode == TriggerType.Attacks || mode == TriggerType.AttackersDeclared || mode == TriggerType.DamageDone || mode == TriggerType.DamageDoneOnce) {
                return true;
            }
        }
        return false;
    }
}
