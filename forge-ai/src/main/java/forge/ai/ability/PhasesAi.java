package forge.ai.ability;

import forge.game.card.CardUtil;
import forge.game.phase.PhaseType;
import forge.game.combat.CombatUtil;
import forge.game.card.CardCollection;
import forge.ai.*;
import forge.game.Game;
import forge.game.GameEntity;
import forge.game.ability.AbilityUtils;
import forge.game.card.Card;
import forge.game.card.CardCollectionView;
import forge.game.card.CardLists;
import forge.game.card.CardPredicates;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.spellability.TargetRestrictions;
import forge.game.zone.ZoneType;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

public class PhasesAi extends SpellAbilityAi {
    @Override
    protected AiAbilityDecision canPlay(Player aiPlayer, SpellAbility sa) {
        // This still needs to be fleshed out
        final TargetRestrictions tgt = sa.getTargetRestrictions();
        final Card source = sa.getHostCard();

        List<Card> tgtCards;
        if (tgt == null) {
            tgtCards = AbilityUtils.getDefinedCards(source, sa.getParam("Defined"), sa);
            if (tgtCards.contains(source)) {
                // Protect it from something
                final boolean isThreatened = ComputerUtil.predictThreatenedObjects(aiPlayer, null, true).contains(source);
                if (isThreatened) {
                    return new AiAbilityDecision(100, AiPlayDecision.WillPlay);
                }
                return new AiAbilityDecision(0, AiPlayDecision.CantPlayAi);
            }

            return new AiAbilityDecision(0, AiPlayDecision.CantPlayAi);
        } else {
            // Galadriel's Dismissal, kicked: this half has no target, the other half names a player
            final boolean elsewhere = sa.getMaxTargets() == 0 && AiController.fixesCastVetoes(aiPlayer);
            if (!elsewhere && !phasesPrefTargeting(tgt, sa, false)) {
                return new AiAbilityDecision(0, AiPlayDecision.CantPlayAi);
            }
        }

        return new AiAbilityDecision(100, AiPlayDecision.WillPlay);
    }

    @Override
    protected AiAbilityDecision doTriggerNoCost(Player aiPlayer, SpellAbility sa, boolean mandatory) {
        final TargetRestrictions tgt = sa.getTargetRestrictions();

        if (tgt == null) {
            if (mandatory) {
                return new AiAbilityDecision(50, AiPlayDecision.MandatoryPlay);
            } else if (sa.hasParam("AllValid") && AiController.fixesCastVetoes(aiPlayer)) {
                // The City on the Edge of Forever: everything phases out, for good as long as its token lives
                final CardCollection all = CardLists.getValidCards(aiPlayer.getGame().getCardsIn(ZoneType.Battlefield),
                        sa.getParam("AllValid").split(","), aiPlayer, sa.getHostCard(), sa);
                final int theirs = ComputerUtilCard.evaluatePermanentList(CardLists.filterControlledBy(all, aiPlayer.getOpponents()));
                final int mine = ComputerUtilCard.evaluatePermanentList(CardLists.filterControlledBy(all, aiPlayer));
                return theirs > mine + 3 ? new AiAbilityDecision(100, AiPlayDecision.WillPlay)
                        : new AiAbilityDecision(0, AiPlayDecision.CantPlayAi);
            } else {
                return new AiAbilityDecision(0, AiPlayDecision.CantPlayAi);
            }
        }

        // Guardian of Faith: "when this enters, any number of other target creatures you control
        // phase out". phasesPrefTargeting is a stub that prefers nothing, so this was refused
        // whenever checkETBEffects asked, and the Guardian was never cast. Any number includes
        // none: phase out the AI's creatures the stack or this combat would destroy, if any.
        if (sa.getSubAbility() != null && sa.getSubAbility().getParamOrDefault("StaticAbilities", "").equals("CantPhaseIn") && AiController.fixesCastVetoes(aiPlayer)) {
            // The Phasing of Zhalfir: it phases out and cannot phase in again, so it is removal
            sa.resetTargets();
            final CardCollection theirs = CardLists.filter(CardUtil.getValidCardsToTarget(sa), c -> c.getController().isOpponentOf(aiPlayer));
            if (!theirs.isEmpty()) {
                sa.getTargets().add(ComputerUtilCard.getMostExpensivePermanentAI(theirs));
                return new AiAbilityDecision(100, AiPlayDecision.WillPlay);
            }
        }
        if (sa.getMinTargets() == 0 && AiController.fixesCastVetoes(aiPlayer)) {
            sa.resetTargets();
            final List<Card> targetable = CardLists.getTargetableCards(
                    aiPlayer.getCardsIn(ZoneType.Battlefield), sa);
            for (final Card c : Threatened.among(aiPlayer, sa, targetable)) {
                if (sa.getTargets().size() >= sa.getMaxTargets()) {
                    break;
                }
                sa.getTargets().add(c);
            }
            return new AiAbilityDecision(100, AiPlayDecision.WillPlay);
        }

        if (phasesPrefTargeting(tgt, sa, mandatory)) {
            return new AiAbilityDecision(100, AiPlayDecision.WillPlay);
        } else if (mandatory) {
            // not enough preferred targets, but mandatory so keep going:
            if (sa.isTargetNumberValid()) {
                return new AiAbilityDecision(100, AiPlayDecision.WillPlay);
            } else {
                // no valid targets, but mandatory so try to find something
                if (phasesUnpreferredTargeting(aiPlayer.getGame(), sa, mandatory)) {
                    return new AiAbilityDecision(100, AiPlayDecision.WillPlay);
                } else {
                    sa.resetTargets();
                    return new AiAbilityDecision(0, AiPlayDecision.CantPlayAi);
                }
            }
        }

        return new AiAbilityDecision(0, AiPlayDecision.CantPlayAi);
    }

    @Override
    public AiAbilityDecision chkDrawback(Player aiPlayer, SpellAbility sa) {
        final TargetRestrictions tgt = sa.getTargetRestrictions();

        if (tgt != null && !(sa.getMaxTargets() == 0 && AiController.fixesCastVetoes(aiPlayer))) {
            if (!phasesPrefTargeting(tgt, sa, false)) {
                return new AiAbilityDecision(0, AiPlayDecision.TargetingFailed);
            }
        }

        return new AiAbilityDecision(100, AiPlayDecision.WillPlay);
    }

    private boolean phasesPrefTargeting(final TargetRestrictions tgt, final SpellAbility sa,
            final boolean mandatory) {
        // Card source = sa.getHostCard();

        // List<Card> phaseList =
        // AllZoneUtil.getCardsIn(Zone.Battlefield).getTargetableCards(source)
        // .getValidCards(tgt.getValidTgts(), source.getController(), source);

        // List<Card> aiPhaseList =
        // phaseList.getController(AllZone.getComputerPlayer());

        // If Something in the Phase List might die from a bad combat, or a
        // spell on the stack save it

        // List<Card> humanPhaseList =
        // phaseList.getController(AllZone.getHumanPlayer());

        // If something in the Human List is causing issues, phase it out

        final Player ai = sa.getActivatingPlayer();
        if (!AiController.fixesCastVetoes(ai)) {
            return false;
        }
        sa.resetTargets();
        if (tgt.canTgtPlayer()) {
            final Player whose = whoseCreaturesPhaseOut(ai);
            if (whose == null || !sa.canTarget(whose)) {
                return false;
            }
            sa.getTargets().add(whose);
            return true;
        }
        // save what is about to be lost; else, when the attack would hurt badly, the attackers that hurt most
        CardCollection wanted = Threatened.among(ai, null, CardLists.getTargetableCards(ai.getCardsIn(ZoneType.Battlefield), sa));
        if (wanted.isEmpty() && attackHurts(ai)) {
            wanted = CardLists.getTargetableCards(ai.getGame().getCombat().getAttackersOf(ai), sa);
            CardLists.sortByPowerDesc(wanted);
        }
        for (final Card c : wanted) {
            if (sa.getTargets().size() >= sa.getMaxTargets()) {
                break;
            }
            sa.getTargets().add(c);
        }
        return sa.isTargetNumberValid() && !sa.getTargets().isEmpty();
    }

    /** The opponent has declared an attack that leaves the AI's life in danger, and blocks are still to come. */
    private static boolean attackHurts(final Player ai) {
        final Game game = ai.getGame();
        return game.getCombat() != null && game.getPhaseHandler().getPlayerTurn().isOpponentOf(ai)
                && game.getPhaseHandler().is(PhaseType.COMBAT_DECLARE_ATTACKERS)
                && !game.getCombat().getAttackersOf(ai).isEmpty()
                && ComputerUtilCombat.lifeInDanger(ai, game.getCombat());
    }

    /**
     * "Each creature target player controls phases out": the AI's own to save them from a sweep, an attacker's to stop the
     * attack, or a defender's when the attack that follows would then be lethal. Null when none of that is at hand.
     */
    private static Player whoseCreaturesPhaseOut(final Player ai) {
        final Game game = ai.getGame();
        final CardCollection mine = ai.getCreaturesInPlay();
        final CardCollection lost = Threatened.among(ai, null, mine);
        if (!lost.isEmpty() && 2 * ComputerUtilCard.evaluateCreatureList(lost) >= ComputerUtilCard.evaluateCreatureList(mine)) {
            return ai;
        }
        if (attackHurts(ai)) {
            return game.getPhaseHandler().getPlayerTurn();
        }
        final Player opp = ai.getWeakestOpponent();
        if (game.getPhaseHandler().is(PhaseType.MAIN1, ai) && game.getStack().isEmpty()
                && opp.getCreaturesInPlay().anyMatch(Card::isUntapped)) {
            int power = 0;
            for (final Card c : mine) {
                if (CombatUtil.canAttack(c, opp)) {
                    power += Math.max(0, c.getNetCombatDamage());
                }
            }
            if (power >= opp.getLife()) {
                return opp;
            }
        }
        return null;
    }

    private boolean phasesUnpreferredTargeting(final Game game, final SpellAbility sa, final boolean mandatory) {
        final Card source = sa.getHostCard();

        CardCollectionView list = CardLists.getTargetableCards(game.getCardsIn(ZoneType.Battlefield), sa);

        // in general, if it's our own creature, choose the weakest one, if it's the opponent's creature,
        // choose the strongest one
        if (!list.isEmpty()) {
            Predicate<Card> isController = CardPredicates.isController(source.getController());
            CardCollectionView oppList = CardLists.filter(list, isController.negate());
            sa.resetTargets();
            sa.getTargets().add(!oppList.isEmpty() ? ComputerUtilCard.getBestAI(oppList) : ComputerUtilCard.getWorstAI(list));
            return true;
        }

        return false;
    }

    @Override
    public <T extends GameEntity> T chooseSingleEntity(Player ai, SpellAbility sa, Collection<T> options, boolean isOptional, Player targetedPlayer, Map<String, Object> params) {
        // TODO: improve the selection logic, e.g. for cards like Change of Plans. Currently will
        //  confirm everything unless AILogic is "DontPhaseOut", in which case it'll confirm nothing.
        if ("DontPhaseOut".equals(sa.getParam("AILogic"))) {
            return null;
        }

        return super.chooseSingleEntity(ai, sa, options, isOptional, targetedPlayer, params);
    }
}
