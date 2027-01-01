package forge.ai.ability;

import forge.game.combat.CombatUtil;
import forge.ai.*;
import forge.game.ability.ApiType;
import forge.game.card.Card;
import forge.game.card.CardCollection;
import forge.game.card.CardLists;
import forge.game.card.CardUtil;
import forge.game.combat.Combat;
import forge.game.cost.CostPutCounter;
import forge.game.phase.PhaseHandler;
import forge.game.phase.PhaseType;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.spellability.SpellPermanent;
import forge.game.zone.ZoneType;
import forge.util.FileSection;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Abilities that make an Effect for the player who uses them, on cards that do not tell the AI what the Effect is for.
 * EffectAi refused them all: planeswalkers' emblems, "you may cast that card from your graveyard this turn" (Emry),
 * "whenever a creature deals combat damage this turn, draw a card", "can't be blocked this turn". What the Effect does
 * is read from its parts here. An Effect of none of these kinds is still refused.
 */
final class OwnEffect {
    private OwnEffect() {
    }

    /** Null when the Effect is of a kind that is not known here. */
    static AiAbilityDecision judge(final Player ai, final SpellAbility sa) {
        if (sa.hasParam("EffectOwner")) {
            return null;
        }
        final PhaseHandler ph = ai.getGame().getPhaseHandler();
        final boolean ownMain = ph.isPlayerTurn(ai) && ph.getPhase().isMain() && ai.getGame().getStack().isEmpty();
        final List<Map<String, String>> statics = parts(sa, "StaticAbilities");
        final List<Map<String, String>> triggers = parts(sa, "Triggers");

        if ("Permanent".equals(sa.getParam("Duration")) && sa.getParamOrDefault("Name", "").startsWith("Emblem") && !sa.usesTargeting()) {
            return ownMain ? yes() : no(AiPlayDecision.AnotherTime);
        }
        for (final Map<String, String> st : statics) {
            if ("True".equals(st.get("MayPlay")) && "Graveyard".equals(st.get("AffectedZone"))) {
                return st.containsKey("RaiseCost") ? null : ownMain ? castFromGraveyard(ai, sa, st) : no(AiPlayDecision.AnotherTime);
            }
            if ("CantBlockBy".equals(st.get("Mode")) && !sa.usesTargeting() && isSelf(sa, st.get("ValidAttacker"))) {
                return EffectAi.makeUnblockable(ai, sa, new CardCollection(sa.getHostCard()), false);
            }
        }
        if (statics.size() == 1 && triggers.isEmpty() && "CombatDamageToughness".equals(statics.get(0).get("Mode")) && sa.usesTargeting()) {
            return byToughness(ai, sa);
        }
        if (statics.size() == 1 && triggers.isEmpty() && "MustAttack".equals(statics.get(0).get("Mode")) && !sa.usesTargeting()
                && statics.get(0).getOrDefault("ValidCreature", "").equals("Creature.OppCtrl")) {
            return forceAttack(ai);
        }
        if (addsLoyalty(sa)) {
            return !ownMain ? no(AiPlayDecision.AnotherTime) : sa.usesTargeting() ? aimLoyalty(ai, sa, statics, triggers) : yes();
        }
        if (triggers.size() == 1 && statics.isEmpty()) {
            return onDamage(ai, sa, triggers.get(0));
        }
        if (sa.isSpell() && !sa.usesTargeting() && sa.getParamOrDefault("RememberObjects", "").contains("Targeted")
                && sa.getSubAbility() != null && sa.getSubAbility().usesTargeting()) {
            return yes(); // Recommission: what the Effect adds to what follows. What follows is judged on its own.
        }
        return null;
    }

    /** Bident of Thassa: their creatures must attack this turn, into blockers that kill them for nothing. */
    private static AiAbilityDecision forceAttack(final Player ai) {
        final PhaseHandler ph = ai.getGame().getPhaseHandler();
        final Player opp = ph.getPlayerTurn();
        if (!opp.isOpponentOf(ai) || !ph.getPhase().isBefore(PhaseType.COMBAT_BEGIN) || !ai.getGame().getStack().isEmpty()) {
            return no(AiPlayDecision.AnotherTime);
        }
        final List<Card[]> gifts = ControlledTurn.badAttacks(opp, ai);
        int value = 0;
        int damage = 0;
        for (final Card[] pair : gifts) {
            value += ComputerUtilCard.evaluateCreature(pair[0]);
            damage -= pair[0].getNetCombatDamage();
        }
        for (final Card c : opp.getCreaturesInPlay()) {
            damage += CombatUtil.canAttack(c, ai) ? c.getNetCombatDamage() : 0;
        }
        return value >= 150 && damage < ai.getLife() / 3 ? yes() : no(AiPlayDecision.CantPlayAi);
    }

    /** Emry, Zul Ashur, Jace, Liliana: a card in the graveyard that the AI would cast and can pay for on top of this. */
    private static AiAbilityDecision castFromGraveyard(final Player ai, final SpellAbility sa, final Map<String, String> st) {
        final Card source = sa.getHostCard();
        final CardCollection cards = new CardCollection();
        if (sa.usesTargeting()) {
            sa.resetTargets();
            cards.addAll(CardUtil.getValidCardsToTarget(sa));
            cards.removeIf(c -> !c.isInZone(ZoneType.Graveyard) || !c.getOwner().equals(ai));
        } else {
            cards.addAll(CardLists.getValidCards(ai.getCardsIn(ZoneType.Graveyard), st.get("Affected"), ai, source, sa));
        }
        cards.removeIf(c -> c.isLand() || c.getName().equals(source.getName()));
        CardLists.sortByCmcDesc(cards);
        final int price = sa.getPayCosts().getTotalMana() == null ? 0 : sa.getPayCosts().getTotalMana().getCMC();
        final AiController brains = (forge.ai.PlayerControllerAi.own(ai.getController())).getAi();
        for (final Card c : cards) {
            for (final SpellAbility spell : ComputerUtilAbility.getSpellAbilities(new CardCollection(c), ai)) {
                if (spell.getApi() == ApiType.Counter || (spell.getApi() == ApiType.Effect && !(spell instanceof SpellPermanent))) {
                    continue; // nothing to counter now; and an Effect could ask this question again
                }
                final SpellAbility test = spell.copy();
                test.getRestrictions().setZone(ZoneType.Graveyard);
                test.setActivatingPlayer(ai);
                if (ComputerUtilMana.canPayManaCost(test, ai, price, false) && wouldCast(brains, ai, test)) {
                    if (sa.usesTargeting()) {
                        sa.getTargets().add(c);
                    }
                    return yes();
                }
            }
        }
        return no(AiPlayDecision.TargetingFailed);
    }

    private static boolean wouldCast(final AiController brains, final Player ai, final SpellAbility spell) {
        final AiPlayDecision answer = brains.canPlaySa(spell);
        // permanents are held for the second main phase, which is still this turn
        return answer == AiPlayDecision.WillPlay || (spell instanceof SpellPermanent
                && ai.getGame().getPhaseHandler().is(PhaseType.MAIN1, ai) && (answer == AiPlayDecision.WaitForMain2
                || answer == AiPlayDecision.AnotherTime || answer == AiPlayDecision.MissingPhaseRestrictions));
    }

    private static boolean addsLoyalty(final SpellAbility sa) {
        return sa.isPwAbility() && sa.getPayCosts().hasSpecificCostType(CostPutCounter.class);
    }

    /** Kaito, Nahiri: something of the opponent's. Tamiyo: the AI's own attackers. All of them say "up to". */
    private static AiAbilityDecision aimLoyalty(final Player ai, final SpellAbility sa, final List<Map<String, String>> statics,
            final List<Map<String, String>> triggers) {
        sa.resetTargets();
        final CardCollection options = new CardCollection(CardUtil.getValidCardsToTarget(sa));
        final boolean holdsBack = statics.stream().anyMatch(st -> st.getOrDefault("Mode", "").matches("(CantAttack|CantBlock).*"));
        final boolean rewards = statics.isEmpty() && triggers.stream().anyMatch(t -> t.getOrDefault("Mode", "").startsWith("Damage"));
        if (holdsBack || rewards) {
            options.removeIf(c -> !c.isCreature() || c.getController().isOpponentOf(ai) != holdsBack);
            if (rewards) {
                options.removeIf(c -> !ComputerUtilCard.doesSpecifiedCreatureAttackAI(ai, c));
            }
            ComputerUtilCard.sortByEvaluateCreature(options);
            for (final Card c : options) {
                if (sa.getTargets().size() < sa.getMaxTargets() && sa.canTarget(c)) {
                    sa.getTargets().add(c);
                }
            }
        }
        // no good target, or an Effect that needs thought: the loyalty alone is worth it when no target is asked for
        return sa.isTargetNumberValid() ? yes() : no(AiPlayDecision.TargetingFailed);
    }

    /** "Whenever a creature deals combat damage to a player this turn, draw a card": once it is known which ones will. */
    private static AiAbilityDecision onDamage(final Player ai, final SpellAbility sa, final Map<String, String> trigger) {
        final String mode = trigger.getOrDefault("Mode", "");
        if (!mode.startsWith("DamageDone") || !"True".equals(trigger.get("CombatDamage"))
                || !trigger.getOrDefault("ValidTarget", "").contains("Player")) {
            return null;
        }
        final Combat combat = ai.getGame().getCombat();
        if (combat == null || !ai.getGame().getPhaseHandler().is(PhaseType.COMBAT_DECLARE_BLOCKERS, ai) || !ai.getGame().getStack().isEmpty()) {
            return no(AiPlayDecision.WaitForCombat);
        }
        final Card source = sa.getHostCard();
        final CardCollection through = CardLists.filter(combat.getAttackers(),
                c -> combat.isUnblocked(c) && c.getNetCombatDamage() > 0 && combat.getDefenderByAttacker(c) instanceof Player);
        if (sa.usesTargeting()) {
            sa.resetTargets();
            through.removeIf(c -> !sa.canTarget(c) || c.getNetCombatDamage() < 2);
            CardLists.sortByPowerDesc(through);
            if (through.isEmpty()) {
                return no(AiPlayDecision.TargetingFailed);
            }
            sa.getTargets().add(through.get(0));
            return yes();
        }
        return CardLists.getValidCards(through, trigger.getOrDefault("ValidSource", "Creature.YouCtrl"), ai, source, sa).isEmpty()
                ? no(AiPlayDecision.CantPlayAi) : yes();
    }

    /** Bill the Pony, Plagon: an attacker that nobody blocked and that is tougher than it is strong. */
    private static AiAbilityDecision byToughness(final Player ai, final SpellAbility sa) {
        final Combat combat = ai.getGame().getCombat();
        if (combat == null || !ai.getGame().getPhaseHandler().is(PhaseType.COMBAT_DECLARE_BLOCKERS, ai) || !ai.getGame().getStack().isEmpty()) {
            return no(AiPlayDecision.WaitForCombat);
        }
        Card best = null;
        int gain = 1; // at least two more damage
        for (final Card c : combat.getAttackers()) {
            final int more = c.getNetToughness() - c.getNetCombatDamage();
            if (more > gain && combat.isUnblocked(c) && sa.canTarget(c)) {
                best = c;
                gain = more;
            }
        }
        if (best == null) {
            return no(AiPlayDecision.TargetingFailed);
        }
        sa.resetTargets();
        sa.getTargets().add(best);
        return yes();
    }

    private static boolean isSelf(final SpellAbility sa, final String valid) {
        return valid != null && (valid.endsWith(".EffectSource") || (valid.equals("Card.IsRemembered") && "Self".equals(sa.getParam("RememberObjects"))));
    }

    private static List<Map<String, String>> parts(final SpellAbility sa, final String param) {
        final List<Map<String, String>> out = new ArrayList<>();
        if (sa.hasParam(param)) {
            for (final String name : sa.getParam(param).split(",")) {
                out.add(FileSection.parseToMap(sa.getSVar(name), FileSection.DOLLAR_SIGN_KV_SEPARATOR));
            }
        }
        return out;
    }

    private static AiAbilityDecision yes() {
        return new AiAbilityDecision(100, AiPlayDecision.WillPlay);
    }

    private static AiAbilityDecision no(final AiPlayDecision why) {
        return new AiAbilityDecision(0, why);
    }
}
