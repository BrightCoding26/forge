package forge.ai.ability;

import forge.game.combat.CombatUtil;
import forge.ai.LostTrigger;
import forge.game.phase.PhaseType;
import forge.game.phase.PhaseHandler;
import forge.game.combat.Combat;
import forge.game.card.CardLists;
import forge.ai.AiAbilityDecision;
import forge.ai.AiController;
import forge.ai.AiPlayDecision;
import forge.ai.ComputerUtilCard;
import forge.ai.SpellAbilityAi;
import forge.ai.SpellApiToAi;
import forge.game.card.Card;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;

public class AnimateAllAi extends SpellAbilityAi {

    @Override
    protected AiAbilityDecision canPlay(Player aiPlayer, SpellAbility sa) {
        String logic = sa.getParamOrDefault("AILogic", "");

        if ("CreatureAdvantage".equals(logic) && !aiPlayer.getCreaturesInPlay().isEmpty()) {
            // TODO: improve this or implement a better logic for abilities like Oko, the Trickster ultimate
            for (Card c : aiPlayer.getCreaturesInPlay()) {
                if (ComputerUtilCard.doesCreatureAttackAI(aiPlayer, c)) {
                    return new AiAbilityDecision(100, AiPlayDecision.WillPlay);
                }
            }
        }

        if ("Always".equals(logic)) {
            return new AiAbilityDecision(100, AiPlayDecision.WillPlay);
        }
        // Hour of Devastation: "all creatures lose indestructible, then 5 damage to each creature".
        // The keyword loss only sets up the sweep behind it, but refusing it here meant the sweep
        // was never weighed. Judge the spell by the sweep, with the logic that sweep uses when it
        // heads a spell: a rider's check would accept a wipe that kills nothing.
        final SpellAbility sub = sa.getSubAbility();
        if (logic.isEmpty() && sub != null && onlyRemovesKeywords(sa) && AiController.fixesCastVetoes(aiPlayer)) {
            final SpellAbilityAi subAi = SpellApiToAi.Converter.get(sub);
            if (subAi instanceof DamageAllAi damageAll) {
                return damageAll.checkApiLogic(aiPlayer, sub);
            }
            if (subAi instanceof DestroyAllAi destroyAll) {
                return destroyAll.checkApiLogic(aiPlayer, sub);
            }
        }
        if (logic.isEmpty() && !sa.usesTargeting() && sa.getParamOrDefault("Power", "").matches("\\d+")
                && sa.getParamOrDefault("ValidCards", "").matches("Creature[^,]*YouCtrl[^,]*") && AiController.fixesCastVetoes(aiPlayer)) {
            return overrun(aiPlayer, sa);
        }
        return new AiAbilityDecision(0, AiPlayDecision.CantPlayAi);
    }

    /**
     * Allosaurus Shepherd: "each Elf you control has base power and toughness 5/5 until end of turn". Asked once
     * blockers are declared, when what it adds is known: the damage that gets through, and the fights it wins.
     */
    private static AiAbilityDecision overrun(final Player ai, final SpellAbility sa) {
        final PhaseHandler ph = ai.getGame().getPhaseHandler();
        final Combat combat = ai.getGame().getCombat();
        if (ph.is(PhaseType.MAIN1, ai) && ai.getGame().getStack().isEmpty() && worthAttackingWith(ai, sa)) {
            return new AiAbilityDecision(100, AiPlayDecision.WillPlay);
        }
        if (combat == null || !ph.is(PhaseType.COMBAT_DECLARE_BLOCKERS) || !ai.getGame().getStack().isEmpty()) {
            return new AiAbilityDecision(0, AiPlayDecision.WaitForCombat);
        }
        final int power = Integer.parseInt(sa.getParam("Power"));
        int damage = 0;
        int through = 0;
        int fights = 0;
        for (final Card c : CardLists.getValidCards(ai.getCreaturesInPlay(), sa.getParam("ValidCards"), ai, sa.getHostCard(), sa)) {
            final int gain = power - c.getCurrentPower();
            if (combat.isAttacking(c) && combat.isUnblocked(c) && combat.getDefenderByAttacker(c) instanceof Player) {
                damage += gain;
            } else if (combat.isBlocked(c) || combat.isBlocking(c)) {
                fights += gain > 0 ? 1 : 0;
            }
        }
        for (final Card c : combat.getAttackers()) {
            if (c.getController().equals(ai) && combat.isUnblocked(c)) {
                through += c.getNetCombatDamage();
            }
        }
        final Player opp = ai.getWeakestOpponent();
        final boolean lethal = opp != null && damage > 0 && through < opp.getLife() && through + damage >= opp.getLife();
        return lethal || fights >= 2 || damage + 4 * fights >= 6 ? new AiAbilityDecision(100, AiPlayDecision.WillPlay)
                : new AiAbilityDecision(0, AiPlayDecision.CantPlayAi);
    }

    /**
     * Before the attack, for a board of small creatures that would stay at home: with three or more that gain nine power
     * together, or when those the opponent cannot block are enough to win.
     */
    private static boolean worthAttackingWith(final Player ai, final SpellAbility sa) {
        final int power = Integer.parseInt(sa.getParam("Power"));
        int attackers = 0;
        int gain = 0;
        for (final Card c : CardLists.getValidCards(ai.getCreaturesInPlay(), sa.getParam("ValidCards"), ai, sa.getHostCard(), sa)) {
            if (CombatUtil.canAttack(c)) {
                attackers++;
                gain += Math.max(0, power - c.getCurrentPower());
            }
        }
        final Player opp = ai.getWeakestOpponent();
        if (opp == null || gain == 0) {
            return false;
        }
        final int blockers = CardLists.count(opp.getCreaturesInPlay(), Card::isUntapped);
        return attackers >= 3 && gain >= 9 || (attackers - blockers) * power >= opp.getLife();
    }

    @Override
    protected AiAbilityDecision doTriggerNoCost(Player aiPlayer, SpellAbility sa, boolean mandatory) {
        if (mandatory) {
            return super.doTriggerNoCost(aiPlayer, sa, mandatory);
        }
        // Song of Freyalise: "until your next turn, creatures you control gain '{T}: Add one mana of
        // any color'". checkETBEffects asks each saga chapter whether the AI would choose it, and
        // refusing this one vetoed the saga. Giving only the AI's own creatures something costs it
        // nothing.
        if (!sa.hasParam("AILogic") && onlyAddsToOwnCreatures(sa) && AiController.fixesCastVetoes(aiPlayer)) {
            return new AiAbilityDecision(100, AiPlayDecision.WillPlay);
        }
        // Cyberdrive Awakener: "each noncreature artifact you control becomes a 4/4 artifact creature until end of turn"
        if (!sa.hasParam("AILogic") && LostTrigger.makesAttackers(sa) && AiController.fixesCastVetoes(aiPlayer)) {
            return new AiAbilityDecision(100, AiPlayDecision.WillPlay);
        }
        return canPlay(aiPlayer, sa);
    }

    /** It takes keywords away and changes nothing else. */
    private static boolean onlyRemovesKeywords(final SpellAbility sa) {
        return sa.hasParam("RemoveKeywords") && !sa.hasParam("Power") && !sa.hasParam("Toughness")
                && !sa.hasParam("Types") && !sa.hasParam("Keywords") && !sa.hasParam("Abilities")
                && !sa.hasParam("Triggers") && !sa.hasParam("RemoveAllAbilities");
    }

    /** It affects only creatures its controller controls, and only adds to them. */
    private static boolean onlyAddsToOwnCreatures(final SpellAbility sa) {
        final String valid = sa.getParamOrDefault("ValidCards", "");
        return valid.startsWith("Creature") && valid.contains("YouCtrl")
                && (sa.hasParam("Abilities") || sa.hasParam("Keywords") || sa.hasParam("Triggers"))
                && !sa.hasParam("RemoveKeywords") && !sa.hasParam("RemoveAllAbilities")
                && !sa.hasParam("Power") && !sa.hasParam("Toughness") && !sa.hasParam("Types")
                && !sa.hasParam("RemoveCreatureTypes");
    }

}
