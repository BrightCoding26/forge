package forge.ai;

import forge.game.cost.CostTapType;
import forge.game.cost.CostRemoveCounter;
import forge.game.card.CardCollectionView;
import forge.game.cost.CostRemoveAnyCounter;
import forge.game.cost.CostPayLife;
import forge.game.cost.CostPart;
import forge.game.cost.Cost;
import forge.game.trigger.TriggerType;
import forge.game.cost.CostTap;
import forge.game.cost.CostPartMana;
import forge.game.card.CardUtil;
import forge.ai.ability.Threatened;
import forge.game.cost.CostDiscard;
import forge.game.cost.CostExile;
import forge.game.cost.CostSacrifice;
import forge.game.ability.ApiType;
import forge.game.Game;
import forge.game.card.Card;
import forge.game.card.CardCollection;
import forge.game.card.CardLists;
import forge.game.card.CardPredicates;
import forge.game.card.CounterEnumType;
import forge.game.combat.Combat;
import forge.game.keyword.Keyword;
import forge.game.phase.PhaseHandler;
import forge.game.phase.PhaseType;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.zone.ZoneType;

/**
 * Cards the AI is taught one at a time: when to cast this very card, and at what.
 *
 * SpecialCardAi holds the same kind of knowledge, but a card reaches it through an AILogic$ in its script, and
 * a script is read with the fork's fixes on or off. These are asked only with them on
 * ({@link AiController#fixesCastVetoes}), before the ability's own AI, so a run without the fixes plays as it
 * always did. See aiplay/FIXES.md in the simulator's repository for why each card is here.
 *
 * Nothing here may draw from the RNG: a decision that is only thought about must not move the rest of the game.
 */
public final class TaughtCards {
    /** What a card is worth, in the units of ComputerUtilCard.evaluateCreature: a sweep must gain this much. */
    static final int WORTH_A_SWEEP = 200;
    private static final int LIFE_POINT = 12;

    private TaughtCards() {
    }

    /** The decision for a taught card, or null for every other: its ability's own AI decides. */
    static AiAbilityDecision canPlay(final Player ai, final SpellAbility sa) {
        if (sa.getHostCard() == null) {
            return null;
        }
        if (ExtraCombat.gives(sa)) {
            return ExtraCombat.judge(ai, sa);
        }
        final AiAbilityDecision rescue = Rescue.judge(ai, sa);
        if (rescue != null) {
            return rescue;
        }
        if (LifeForCards.isTooDear(ai, sa)) {
            return new AiAbilityDecision(0, AiPlayDecision.CostNotAcceptable);
        }
        if (sa.isActivatedAbility()) {
            return finishes(ai, sa) ? yes() : ability(ai, sa);
        }
        if (!sa.isSpell()) {
            return null;
        }
        if (sa.isSneak()) {
            return sneak(ai, sa);
        }
        switch (sa.getHostCard().getName()) {
        case "Risk Factor":
            return riskFactor(ai, sa);
        case "Scapeshift":
            return MoreTaughtCards.scapeshift(ai, sa);
        case "Brought Back":
            return MoreTaughtCards.broughtBack(ai, sa);
        case "White Sun's Twilight":
            return MoreTaughtCards.whiteSunsTwilight(ai, sa);
        case "Veil of Summer":
            return MoreTaughtCards.veilOfSummer(ai, sa);
        case "Photon Blast Barrage":
            return photonBlastBarrage(ai, sa);
        case "Brazen Bluff":
            return brazenBluff(ai, sa);
        case "Toxic Deluge":
            return toxicDeluge(ai, sa);
        case "The Meathook Massacre":
            return meathookMassacre(ai, sa);
        case "Victimize":
            return victimize(ai, sa);
        case "Diabolic Intent":
            return diabolicIntent(ai, sa);
        case "Jolted Awake":
            return joltedAwake(ai, sa);
        case "Confiscation Coup":
            return confiscationCoup(ai, sa);
        case "Rally the Ancestors":
            return rallyTheAncestors(ai, sa);
        case "Time Stop":
        case "Discontinuity":
            return timeStop(ai);
        case "Glorious End":
            return MoreTaughtCards.gloriousEnd(ai);
        case "Last March of the Ents":
            return lastMarchOfTheEnts(ai, sa);
        case "Seize the Storm":
            return seizeTheStorm(ai);
        case "Wrath of the Skies":
            return wrathOfTheSkies(ai, sa);
        case "Shatter the Sky":
            return shatterTheSky(ai);
        default:
            final AiAbilityDecision tempo = TempoPlans.spell(ai, sa);
            if (tempo != null) {
                return tempo;
            }
            final AiAbilityDecision more = MoreTaughtCards.spell(ai, sa);
            return more != null ? more : rummages(sa) ? rummage(ai, sa) : flings(sa) ? fling(ai, sa) : replays(sa) ? replay(ai, sa)
                    : cantrips(sa) ? cantrip(ai, sa) : null;
        }
    }

    /** Abilities of permanents, recognised by what they do rather than by name where many cards share them. */
    private static AiAbilityDecision ability(final Player ai, final SpellAbility sa) {
        if (flipsItself(sa)) {
            return flip(ai, sa);
        }
        if ("Harnessed".equals(sa.getParam("Attributes"))) {
            return harness(ai, sa);
        }
        if (sa.getHostCard().getName().equals("The Aetherspark") && sa.getApi() == ApiType.Attach) {
            return aetherspark(ai, sa);
        }
        if (savesAnother(sa)) {
            return saveAnother(ai, sa);
        }
        if (buysTopCard(sa)) {
            return buyTopCard(ai, sa);
        }
        if (eatsGraveyards(sa)) {
            return eatGraveyard(ai, sa);
        }
        if (Trade.givesUpManaSource(ai, sa)) {
            return no(AiPlayDecision.CostNotAcceptable);
        }
        if (cashesIn(sa)) {
            return cashIn(ai, sa);
        }
        if (hardens(sa)) {
            return harden(ai, sa);
        }
        if (copiesAbilities(sa)) {
            return copyAbility(ai, sa);
        }
        final AiAbilityDecision more = MoreTaughtCards.ability(ai, sa);
        if (more != null) {
            return more;
        }
        switch (sa.getHostCard().getName()) {
        case "Arcum Dagsson":
            return arcumDagsson(ai, sa);
        case "Shuri, Wakandan Inventor":
            return sa.getApi() == ApiType.TargetOnly ? shuri(ai, sa) : null;
        default:
            return null;
        }
    }

    /** Gogo, Lithoform Engine, Weaver of Harmony: "copy target activated or triggered ability you control". */
    private static boolean copiesAbilities(final SpellAbility sa) {
        return sa.getApi() == ApiType.CopySpellAbility && sa.usesTargeting() && sa.getParamOrDefault("TargetType", "").contains("Triggered.YouCtrl");
    }

    /**
     * With an ability of its own on the stack that is as good the second time: it draws, makes tokens, hurts the opponent.
     * CopySpellAbilityAi refuses everything that is not a spell.
     */
    private static AiAbilityDecision copyAbility(final Player ai, final SpellAbility sa) {
        final SpellAbility top = ai.getGame().getStack().isEmpty() ? null : ai.getGame().getStack().peekAbility();
        if (top == null || top.isSpell() || !ai.equals(top.getActivatingPlayer()) || top.isManaAbility() || top.cantBeCopied()
                || !sa.canTargetSpellAbility(top) || !goodAgain(ai, top)) {
            return no(AiPlayDecision.AnotherTime);
        }
        final Cost cost = sa.getPayCosts();
        final boolean choosesX = cost.hasManaCost() && cost.getTotalMana().countX() > 0;
        if (cost.getCostParts().stream().anyMatch(p -> !(p instanceof CostPartMana || p instanceof CostTap || p instanceof CostRemoveCounter
                || p instanceof CostTapType || p instanceof CostPayLife)) || (cost.hasSpecificCostType(CostPayLife.class) && ai.getLife() < 10)) {
            return no(AiPlayDecision.CostNotAcceptable);
        }
        if (cost.hasSpecificCostType(CostTapType.class) && !ai.getGame().getPhaseHandler().is(PhaseType.MAIN2, ai)) {
            return no(AiPlayDecision.CostNotAcceptable); // the creatures it taps may still want to fight
        }
        sa.resetTargets();
        sa.getTargets().add(top);
        if (choosesX) {
            final int times = Math.min(3, ComputerUtilCost.setMaxXValue(sa, ai, false));
            if (times < 1 || !manaIsSpare(ai, sa, times * cost.getTotalMana().countX())) {
                return no(AiPlayDecision.CantAffordX);
            }
            sa.setXManaCostPaid(times);
            return yes();
        }
        return !cost.hasManaCost() || manaIsSpare(ai, sa, cost.getTotalMana().getCMC()) ? yes() : no(AiPlayDecision.CantAfford);
    }

    private static boolean goodAgain(final Player ai, final SpellAbility top) {
        final ApiType api = top.getApi();
        if (api == null || top.hasParam("UnlessCost") || top.hasParam("ConditionDefined")) {
            return false;
        }
        final String defined = top.getParamOrDefault("Defined", "You");
        final Object aimed = top.usesTargeting() && top.getTargets().size() == 1 ? top.getTargets().get(0) : null;
        switch (api) {
        case Draw:
            return ("You".equals(defined) || ai.equals(aimed)) && ai.getCardsIn(ZoneType.Library).size() > 15;
        case Dig:
        case Seek:
        case MakeCard:
            return !top.usesTargeting() && ai.getCardsIn(ZoneType.Library).size() > 15;
        case Token:
            return !top.usesTargeting() && "You".equals(top.getParamOrDefault("TokenOwner", "You"));
        case Investigate:
        case Amass:
        case Connive:
            return true;
        case ChangeZone:
            return !top.usesTargeting() && "Library".equals(top.getParam("Origin"));
        case PutCounter:
        case PutCounterAll:
            return "P1P1".equals(top.getParam("CounterType")) && !top.isCurse()
                    && (!(aimed instanceof Card c) || c.getController().equals(ai));
        case LoseLife:
        case DealDamage:
            return top.usesTargeting() ? aimed instanceof Player p && p.isOpponentOf(ai) : defined.contains("Opponent");
        default:
            return false;
        }
    }

    /** "Target artifact creature's controller sacrifices it, and may put a noncreature artifact from the library into play." */
    private static AiAbilityDecision arcumDagsson(final Player ai, final SpellAbility sa) {
        final Card prize = ComputerUtilCard.getMostExpensivePermanentAI(CardLists.filter(ai.getCardsIn(ZoneType.Library),
                c -> c.isArtifact() && !c.isCreature() && c.isPermanent()));
        sa.resetTargets();
        final CardCollection own = CardLists.filter(CardLists.getTargetableCards(ai.getCreaturesInPlay(), sa), c -> !c.isCommander());
        final Card given = ComputerUtilCard.getWorstCreatureAI(own);
        if (!ai.getGame().getStack().isEmpty() || prize == null || given == null
                || prize.getCMC() < (given.isToken() ? 3 : given.getCMC() + 2)) {
            return no(AiPlayDecision.TargetingFailed);
        }
        sa.getTargets().add(given);
        return yes();
    }

    /** "Target artifact you control becomes a copy of a second target artifact you control until end of turn." */
    private static AiAbilityDecision shuri(final Player ai, final SpellAbility sa) {
        final SpellAbility model = sa.getSubAbility();
        if (model == null || !ai.getGame().getPhaseHandler().is(PhaseType.MAIN1, ai) || !ai.getGame().getStack().isEmpty()) {
            return no(AiPlayDecision.AnotherTime);
        }
        sa.resetTargets();
        model.resetTargets();
        final CardCollection own = CardLists.filter(ai.getCardsIn(ZoneType.Battlefield), c -> c.isArtifact() && sa.canTarget(c));
        final Card best = ComputerUtilCard.getBestCreatureAI(CardLists.filter(own, c -> c.isCreature() && c.getNetPower() >= 4));
        final Card small = best == null ? null : CardLists.filter(own, c -> c != best && !c.isTapped() && !c.isSick() && !c.isEquipment()
                && !c.isLand() && (!c.isCreature() || c.getNetPower() + 2 < best.getNetPower())).stream()
                .min(java.util.Comparator.comparingInt(Trade::value)).orElse(null);
        if (small == null || !ComputerUtilCard.doesSpecifiedCreatureAttackAI(ai, best)) {
            return no(AiPlayDecision.TargetingFailed);
        }
        sa.getTargets().add(small);
        model.getTargets().add(best);
        return yes();
    }

    /** "Target opponent may have this deal 4 damage to them. If they don't, you draw three cards." Good either way. */
    private static AiAbilityDecision riskFactor(final Player ai, final SpellAbility sa) {
        final PhaseHandler ph = ai.getGame().getPhaseHandler();
        final boolean beforeOwnTurn = ph.is(PhaseType.END_OF_TURN) && ai.equals(ph.getNextTurn());
        if (!ai.getGame().getStack().isEmpty() || !(beforeOwnTurn || (ph.is(PhaseType.MAIN2, ai) && manaIsSpare(ai, sa, 3)))
                || ai.getCardsIn(ZoneType.Library).size() < 10) {
            return no(AiPlayDecision.AnotherTime);
        }
        sa.resetTargets();
        final Player opp = ai.getWeakestOpponent();
        if (opp == null || !sa.canTarget(opp)) {
            return no(AiPlayDecision.TargetingFailed);
        }
        sa.getTargets().add(opp);
        return yes();
    }

    /**
     * Goblin Bombardment, Bolas's Citadel, Aetherflux Reservoir: an ability that is not worth its cost is worth it when it
     * ends the game, once or used again and again.
     */
    private static boolean finishes(final Player ai, final SpellAbility sa) {
        final boolean drains = sa.getApi() == ApiType.LoseLife;
        if (!drains && sa.getApi() != ApiType.DealDamage) {
            return false;
        }
        final String amount = sa.getParam(drains ? "LifeAmount" : "NumDmg");
        if (amount == null || !amount.matches("[0-9]+")) {
            return false;
        }
        if (sa.hasParam("DividedAsYouChoose") || (sa.usesTargeting() && sa.getMinTargets() > 1)) {
            return false;
        }
        for (SpellAbility rest = sa.getSubAbility(); rest != null; rest = rest.getSubAbility()) {
            if (rest.usesTargeting() && rest.getMinTargets() > 0) {
                return false; // it would need targets of its own
            }
        }
        final Player opp = ai.getWeakestOpponent();
        if (opp == null || !opp.canLoseLife() || opp.cantLoseForZeroOrLessLife()
                || !(sa.usesTargeting() ? sa.canTarget(opp) : String.valueOf(sa.getParam("Defined")).contains("Opponent"))) {
            return false;
        }
        int times = 1;
        final Cost cost = sa.getPayCosts();
        for (final CostPart part : cost.getCostParts()) {
            if (part instanceof CostPayLife life && life.getAbilityAmount(sa) >= ai.getLife()) {
                return false;
            }
        }
        final CostSacrifice sacrifice = cost.getCostPartByType(CostSacrifice.class);
        if (sacrifice != null && !sacrifice.payCostFromSource() && cost.getCostParts().stream().allMatch(p -> p instanceof CostSacrifice
                || (p instanceof CostPartMana && cost.getTotalMana().getCMC() == 0)) && sacrifice.getAmount().equals("1")) {
            times = CardLists.getValidCards(ai.getCardsIn(ZoneType.Battlefield), sacrifice.getType().split(";"), ai, sa.getHostCard(), sa).size();
        }
        final int once = Integer.parseInt(amount);
        final int each = drains ? once : ComputerUtilCombat.predictDamageTo(opp, once, sa.getHostCard(), false);
        if (each * times < opp.getLife() || !ComputerUtilCost.canPayCost(sa, ai, false)) {
            return false;
        }
        if (sa.usesTargeting()) {
            sa.resetTargets();
            sa.getTargets().add(opp);
        }
        return true;
    }

    /** Mondrak, Drivnod and the other Dominuses: "sacrifice two creatures: put an indestructible counter on this". */
    private static boolean hardens(final SpellAbility sa) {
        return sa.getApi() == ApiType.PutCounter && !sa.usesTargeting() && "Indestructible".equals(sa.getParam("CounterType"))
                && !sa.isPwAbility() && "Self".equals(sa.getParamOrDefault("Defined", "Self"));
    }

    /** Once, for things of little worth, or for anything at all when the creature is about to be destroyed. */
    private static AiAbilityDecision harden(final Player ai, final SpellAbility sa) {
        final Card source = sa.getHostCard();
        final PhaseHandler ph = ai.getGame().getPhaseHandler();
        if (source.hasKeyword(Keyword.INDESTRUCTIBLE) || ai.getLife() < 8) {
            return no(AiPlayDecision.CantPlayAi);
        }
        final boolean saves = !Threatened.among(ai, null, new CardCollection(source)).isEmpty();
        if (!saves && !(ph.is(PhaseType.MAIN2, ai) && ai.getGame().getStack().isEmpty())) {
            return no(AiPlayDecision.AnotherTime);
        }
        for (final CostPart part : sa.getPayCosts().getCostParts()) {
            final int amount = part instanceof CostPartMana ? 0 : part.getAbilityAmount(sa);
            if (part instanceof CostSacrifice sacrifice) {
                final int most = saves ? 160 : 100;
                if (CardLists.count(CardLists.getValidCards(ai.getCardsIn(ZoneType.Battlefield), sacrifice.getType().split(";"), ai, source, sa),
                        c -> !c.isLand() && Trade.value(c) <= most) < amount) {
                    return no(AiPlayDecision.CostNotAcceptable);
                }
            } else if (part instanceof CostDiscard) {
                final CardCollectionView hand = ai.getCardsIn(ZoneType.Hand);
                if (hand.size() < amount || (!saves && CardLists.count(hand, CardPredicates.LANDS) < amount)) {
                    return no(AiPlayDecision.CostNotAcceptable);
                }
            } else if (part instanceof CostRemoveAnyCounter && !saves) {
                return no(AiPlayDecision.CostNotAcceptable);
            }
        }
        return ComputerUtilCost.canPayCost(sa, ai, false) ? yes() : no(AiPlayDecision.CantAfford);
    }

    /** Cryogen Relic: an artifact that draws a card when it leaves, and can be sacrificed for something small on top. */
    private static boolean cashesIn(final SpellAbility sa) {
        final Card source = sa.getHostCard();
        return sa.isActivatedAbility() && ComputerUtilCost.isSacrificeSelfCost(sa.getPayCosts()) && !source.isCreature() && !source.isLand()
                && (!sa.usesTargeting() || sa.getMinTargets() == 0) && !sa.hasParam("AILogic")
                && source.getTriggers().anyMatch(t -> "Battlefield".equals(t.getParam("Origin")) && t.getMode() == TriggerType.ChangesZone
                        && String.valueOf(t.getParam("ValidCard")).contains("Self") && t.ensureAbility() != null
                        && t.ensureAbility().getApi() == ApiType.Draw);
    }

    /** At the end of the opponent's turn, or in the second main phase when something of theirs is tapped, with spare mana. */
    private static AiAbilityDecision cashIn(final Player ai, final SpellAbility sa) {
        final PhaseHandler ph = ai.getGame().getPhaseHandler();
        final int mana = sa.getPayCosts().getTotalMana() == null ? 0 : sa.getPayCosts().getTotalMana().getCMC();
        final boolean beforeOwnTurn = ph.is(PhaseType.END_OF_TURN) && ai.equals(ph.getNextTurn());
        if (!ai.getGame().getStack().isEmpty() || !(beforeOwnTurn || (ph.is(PhaseType.MAIN2, ai) && manaIsSpare(ai, sa, mana)))) {
            return no(AiPlayDecision.AnotherTime);
        }
        if (sa.usesTargeting()) {
            sa.resetTargets();
            final CardCollection theirs = CardLists.filter(CardUtil.getValidCardsToTarget(sa), c -> c.getController().isOpponentOf(ai));
            if (!theirs.isEmpty()) {
                sa.getTargets().add(ComputerUtilCard.getBestAI(theirs));
            }
        }
        return yes();
    }

    /** Lion Sash, Scavenging Ooze, Unlicensed Hearse: exile cards from graveyards again and again, for next to nothing. */
    private static boolean eatsGraveyards(final SpellAbility sa) {
        return sa.getApi() == ApiType.ChangeZone && sa.usesTargeting() && "Graveyard".equals(sa.getParam("Origin"))
                && "Exile".equals(sa.getParam("Destination")) && !sa.isPwAbility() && !sa.hasParam("AILogic")
                && sa.getPayCosts().getCostParts().stream().allMatch(p -> p instanceof CostPartMana || p instanceof CostTap)
                && (sa.getPayCosts().getTotalMana() == null || sa.getPayCosts().getTotalMana().getCMC() <= 3);
    }

    /**
     * With mana that would be wasted: before the own turn begins, or at the end of the own turn. Something the opponent
     * could still use, and for a card that grows by it anything that makes it grow, the own dead lands included. Null
     * when there is no such card: the ability's own AI may know another reason.
     */
    private static AiAbilityDecision eatGraveyard(final Player ai, final SpellAbility sa) {
        final PhaseHandler ph = ai.getGame().getPhaseHandler();
        final int mana = sa.getPayCosts().getTotalMana() == null ? 0 : sa.getPayCosts().getTotalMana().getCMC();
        final boolean beforeOwnTurn = ph.is(PhaseType.END_OF_TURN) && ai.equals(ph.getNextTurn());
        if (!ai.getGame().getStack().isEmpty() || !(beforeOwnTurn || (ph.is(PhaseType.MAIN2, ai) && manaIsSpare(ai, sa, mana)))) {
            return null;
        }
        String wanted = null;
        boolean grows = false;
        for (SpellAbility sub = sa.getSubAbility(); sub != null; sub = sub.getSubAbility()) {
            if (sub.getApi() == ApiType.PutCounter && !sub.usesTargeting()) {
                grows = true;
                wanted = sub.getParam("ConditionPresent");
            }
        }
        sa.resetTargets();
        final CardCollection cards = new CardCollection(CardUtil.getValidCardsToTarget(sa));
        if (grows && ("Permanent".equals(wanted) || "Creature".equals(wanted))) {
            final boolean anyPermanent = "Permanent".equals(wanted);
            cards.removeIf(c -> anyPermanent ? !c.isPermanent() : !c.isCreature());
        }
        final CardCollection theirs = CardLists.filter(cards, c -> c.getOwner().isOpponentOf(ai) && (!c.isLand()));
        final CardCollection dead = new CardCollection();
        if (grows) {
            dead.addAll(CardLists.filter(cards, c -> c.isLand() || (c.isToken() && c.getOwner().equals(ai))));
        }
        while (sa.canAddMoreTarget() && !(theirs.isEmpty() && dead.isEmpty())) {
            final CardCollection from = theirs.isEmpty() ? dead : theirs;
            final Card best = ComputerUtilCard.getBestAI(from);
            from.remove(best);
            if (sa.canTarget(best)) {
                sa.getTargets().add(best);
            }
        }
        return sa.getTargets().isEmpty() ? null : yes();
    }

    /** Fling, Thud: the damage is the power of the creature given up, which is nothing until it has been given up. */
    private static boolean flings(final SpellAbility sa) {
        return sa.getApi() == ApiType.DealDamage && Trade.countsSacrificedPower(sa, "NumDmg");
    }

    private static AiAbilityDecision fling(final Player ai, final SpellAbility sa) {
        final Card ammo = Trade.flung(ai, sa);
        if (ammo == null) {
            return no(AiPlayDecision.CostNotAcceptable);
        }
        sa.resetTargets();
        final int damage = ammo.getNetPower();
        for (final Player opp : ai.getOpponents()) {
            if (sa.canTarget(opp) && ComputerUtilCombat.predictDamageTo(opp, damage, sa.getHostCard(), false) >= opp.getLife()) {
                sa.getTargets().add(opp);
                return yes();
            }
        }
        // it would have died anyway: take the best creature it kills along, or the opponent's life
        final CardCollection victims = CardLists.filter(CardUtil.getValidCardsToTarget(sa), c -> c.isCreature()
                && c.getController().isOpponentOf(ai) && !c.hasKeyword(Keyword.INDESTRUCTIBLE)
                && ComputerUtilCombat.predictDamageTo(c, damage, sa.getHostCard(), false) >= ComputerUtilCombat.getDamageToKill(c, false));
        final Card victim = ComputerUtilCard.getBestCreatureAI(victims);
        final Player face = ai.getWeakestOpponent();
        if (victim != null) {
            sa.getTargets().add(victim);
        } else if (damage >= 3 && face != null && sa.canTarget(face)) {
            sa.getTargets().add(face);
        } else {
            return no(AiPlayDecision.TargetingFailed);
        }
        return yes();
    }

    /** Mizzix's Mastery: exile an instant or sorcery from the own graveyard and cast it for nothing. */
    private static boolean replays(final SpellAbility sa) {
        return sa.getApi() == ApiType.ChangeZone && sa.usesTargeting() && "Graveyard".equals(sa.getParam("Origin"))
                && "Exile".equals(sa.getParam("Destination")) && sa.hasParam("RememberChanged")
                && sa.getSubAbility() != null && sa.getSubAbility().getApi() == ApiType.Play
                && sa.getSubAbility().hasParam("WithoutManaCost");
    }

    private static AiAbilityDecision replay(final Player ai, final SpellAbility sa) {
        if (!ownMain(ai) || !ai.getGame().getStack().isEmpty()) {
            return no(AiPlayDecision.AnotherTime);
        }
        return SpellPlans.castableAgain(ai, sa, c -> (c.isInstant() || c.isSorcery()) && c.getCMC() >= 2, Integer.MAX_VALUE) != null
                ? yes() : no(AiPlayDecision.TargetingFailed);
    }

    /** Charge Through, Captain's Defense: a small trick that draws a card, so it is never worth less than a card. */
    private static boolean cantrips(final SpellAbility sa) {
        return sa.getApi() == ApiType.Pump && sa.usesTargeting() && !sa.isCurse() && sa.getMinTargets() <= 1
                && sa.getHostCard().getCMC() <= 2 && sa.getSubAbility() != null && sa.getSubAbility().getApi() == ApiType.Draw
                && sa.getSubAbility().getParamOrDefault("Defined", "You").equals("You");
    }

    /** On a fighting creature once blockers are known, else before the turn ends. Null: PumpAi may still want it now. */
    private static AiAbilityDecision cantrip(final Player ai, final SpellAbility sa) {
        final PhaseHandler ph = ai.getGame().getPhaseHandler();
        final Combat combat = ai.getGame().getCombat();
        final boolean fight = combat != null && ph.is(PhaseType.COMBAT_DECLARE_BLOCKERS);
        if (!ai.getGame().getStack().isEmpty() || !(fight || ph.is(PhaseType.MAIN2, ai)) || ai.getCardsIn(ZoneType.Library).size() < 5
                || !manaIsSpare(ai, sa, sa.getHostCard().getCMC())) {
            return null;
        }
        sa.resetTargets();
        final CardCollection own = CardLists.filter(CardUtil.getValidCardsToTarget(sa), c -> c.isCreature() && c.getController().equals(ai)
                && (!fight || combat.isAttacking(c) || combat.isBlocking(c)));
        final CardCollection through = fight ? CardLists.filter(own, c -> combat.isAttacking(c) && combat.isUnblocked(c)) : own;
        final Card best = ComputerUtilCard.getBestCreatureAI(through.isEmpty() ? own : through);
        if (best == null) {
            return null;
        }
        sa.getTargets().add(best);
        return yes();
    }

    /** Professional Face-Breaker: "Sacrifice a Treasure: exile the top card of your library. You may play it this turn." */
    private static boolean buysTopCard(final SpellAbility sa) {
        final CostSacrifice cost = sa.getApi() == ApiType.Dig ? sa.getPayCosts().getCostPartByType(CostSacrifice.class) : null;
        return cost != null && "Treasure".equals(cost.getType()) && "Exile".equals(sa.getParam("DestinationZone"))
                && sa.getSubAbility() != null && sa.getSubAbility().getApi() == ApiType.Effect;
    }

    /** With enough other mana to cast what turns up, or a land still to play this turn. */
    private static AiAbilityDecision buyTopCard(final Player ai, final SpellAbility sa) {
        if (!ownMain(ai) || !ai.getGame().getStack().isEmpty() || ai.getCardsIn(ZoneType.Library).size() < 5) {
            return no(AiPlayDecision.AnotherTime);
        }
        final int left = ComputerUtilMana.getAvailableManaEstimate(ai) - 1;
        final boolean landDrop = ai.getLandsPlayedThisTurn() == 0 && !ai.getCardsIn(ZoneType.Hand).anyMatch(Card::isLand);
        final boolean handWaits = ai.getCardsIn(ZoneType.Hand).anyMatch(c -> !c.isLand() && c.getCMC() <= left + 1);
        return !handWaits && (left >= 3 || (landDrop && left >= 1)) ? yes() : no(AiPlayDecision.AnotherTime);
    }

    static AiAbilityDecision yes() {
        return new AiAbilityDecision(100, AiPlayDecision.WillPlay);
    }

    static AiAbilityDecision no(final AiPlayDecision why) {
        return new AiAbilityDecision(0, why);
    }

    static boolean ownMain(final Player ai) {
        final PhaseHandler ph = ai.getGame().getPhaseHandler();
        return ph.is(PhaseType.MAIN1, ai) || ph.is(PhaseType.MAIN2, ai);
    }

    /**
     * No permanent in the hand would have to wait because {@code sa} used up its mana. Instants and sorceries do not
     * count: one still in the hand at this point is waiting for its moment, not for mana.
     */
    static boolean manaIsSpare(final Player ai, final SpellAbility sa, final int cost) {
        final int available = ComputerUtilMana.getAvailableManaEstimate(ai);
        final PhaseHandler ph = ai.getGame().getPhaseHandler();
        final boolean untapsNext = ph.is(PhaseType.END_OF_TURN) && ai.equals(ph.getNextTurn()); // then only what has flash wants it
        return !ai.getCardsIn(ZoneType.Hand).anyMatch(c -> c != sa.getHostCard() && c.isPermanent() && !c.isLand() && (!untapsNext || c.hasKeyword(Keyword.FLASH))
                && c.getCMC() <= available && c.getCMC() > available - cost);
    }

    /**
     * Sneak: after blocks, return an attacker nobody blocked and cast this for its cheaper cost. The attacker's damage is
     * lost and it has to be cast again, so it must be the smaller card. Null when that is so: the spell's own AI decides.
     */
    private static AiAbilityDecision sneak(final Player ai, final SpellAbility sa) {
        final Card host = sa.getHostCard();
        final Combat combat = ai.getGame().getCombat();
        if (combat == null || !ai.getGame().getPhaseHandler().is(PhaseType.COMBAT_DECLARE_BLOCKERS, ai)) {
            return no(AiPlayDecision.WaitForCombat);
        }
        final CardCollection unblocked = CardLists.filter(combat.getUnblockedAttackers(), c -> c.getController().equals(ai));
        if (unblocked.isEmpty() || winsAlready(ai, combat)) {
            return no(AiPlayDecision.CantPlayAi);
        }
        CardLists.sortByPowerAsc(unblocked); // the one ComputerUtil.chooseReturnType gives back
        final Card back = unblocked.get(0);
        final boolean smaller = !back.isToken() && back.getCMC() <= Math.max(2, host.getCMC() - 1)
                || back.isToken() && ComputerUtilCard.evaluateCreature(back) <= 130;
        final boolean hitsAsHard = !host.isCreature() || host.getNetPower() >= back.getNetPower();
        return smaller && hitsAsHard ? null : no(AiPlayDecision.CostNotAcceptable);
    }

    private static boolean winsAlready(final Player ai, final Combat combat) {
        return ai.getOpponents().stream().anyMatch(p -> ComputerUtilCombat.lifeThatWouldRemain(p, combat) <= 0);
    }

    /** 1 damage, and X copies of it: the best creature that dies to all of them together, for no more mana than that takes. */
    private static AiAbilityDecision photonBlastBarrage(final Player ai, final SpellAbility sa) {
        final int most = ComputerUtilCost.setMaxXValue(sa, ai, false);
        final CardCollection prey = CardLists.filter(CardLists.getTargetableCards(ai.getOpponents().getCreaturesInPlay(), sa),
                c -> !c.hasKeyword(Keyword.INDESTRUCTIBLE) && ComputerUtilCombat.getDamageToKill(c, false) <= most + 1
                        && ComputerUtilCombat.predictDamageTo(c, 1, sa.getHostCard(), false) == 1);
        final Card best = ComputerUtilCard.getBestCreatureAI(prey);
        if (best == null || ComputerUtilCard.evaluateCreature(best) < 110) {
            return no(AiPlayDecision.TargetingFailed);
        }
        sa.setXManaCostPaid(Math.max(0, ComputerUtilCombat.getDamageToKill(best, false) - 1));
        sa.resetTargets();
        sa.getTargets().add(best);
        return yes();
    }

    /** Their spell is exiled, or a spell of the AI's is free: good whenever theirs matters, or the AI's does. */
    private static AiAbilityDecision brazenBluff(final Player ai, final SpellAbility sa) {
        final SpellAbility theirs = ai.getGame().getStack().isEmpty() ? null : ai.getGame().getStack().peekAbility();
        if (theirs == null || !theirs.isSpell() || !theirs.getActivatingPlayer().isOpponentOf(ai) || !sa.canTargetSpellAbility(theirs)) {
            return no(AiPlayDecision.AnotherTime);
        }
        final int free = ai.getCardsIn(ZoneType.Hand).stream().filter(c -> c != sa.getHostCard() && !c.isLand() && !c.isCreature())
                .mapToInt(Card::getCMC).max().orElse(0);
        if (theirs.getHostCard().getCMC() < 3 && free < 4) {
            return no(AiPlayDecision.CantPlayAi);
        }
        sa.resetTargets();
        sa.getTargets().add(theirs);
        return yes();
    }

    // -- abilities ---------------------------------------------------------------------------

    /**
     * "Exile this, then return it to the battlefield transformed": the Dominants of Final Fantasy, the Praetors of
     * March of the Machine, Huatli, Nicol Bolas the Ravager. The AI knew "exile this" only as a way to save a
     * creature from removal, so with an empty stack it always refused, and none of them ever turned over.
     */
    private static boolean flipsItself(final SpellAbility sa) {
        final SpellAbility back = sa.getSubAbility();
        return sa.getApi() == ApiType.ChangeZone && !sa.usesTargeting() && "Battlefield".equals(sa.getParam("Origin"))
                && "Exile".equals(sa.getParam("Destination")) && back != null && back.getApi() == ApiType.ChangeZone
                && "True".equals(back.getParam("Transformed")) && "Remembered".equals(back.getParam("Defined"));
    }

    private static AiAbilityDecision flip(final Player ai, final SpellAbility sa) {
        final Card host = sa.getHostCard();
        if (host.isToken() || host.isCloned() || !host.isTransformable()) {
            return no(AiPlayDecision.CantPlayAi); // it would not come back, or not as anything better
        }
        if (sa.getPayCosts().hasSpecificCostType(CostSacrifice.class)) {
            return null; // Elesh Norn: three creatures are a price of their own
        }
        if (ai.getCardsIn(ZoneType.Library).size() < 12) {
            return no(AiPlayDecision.CantPlayAi); // several of them draw or mill many cards
        }
        // one that taps for it cannot attack first; the others have their attack, then turn over
        final PhaseHandler ph = ai.getGame().getPhaseHandler();
        final boolean now = ph.is(PhaseType.MAIN2, ai) || (ph.is(PhaseType.MAIN1, ai)
                && (sa.getPayCosts().hasTapCost() || !host.isCreature() || host.isTapped() || host.isSick()));
        return now ? yes() : no(AiPlayDecision.AnotherTime);
    }

    /** "Harness this": the ability of an Infinity Stone that returns something every turn after that. */
    private static AiAbilityDecision harness(final Player ai, final SpellAbility sa) {
        if (sa.getHostCard().isHarnessed() || !ownMain(ai)) {
            return no(AiPlayDecision.AnotherTime);
        }
        if (sa.getPayCosts().hasSpecificCostType(CostExile.class)) {
            // The Soul Stone, exile a creature: a small one, or one that something better in the graveyard makes good
            final Card given = ComputerUtilCard.getWorstCreatureAI(ai.getCreaturesInPlay());
            final Card back = ComputerUtilCard.getBestCreatureAI(
                    CardLists.filter(ai.getCardsIn(ZoneType.Graveyard), CardPredicates.CREATURES));
            if (given == null || given.isCommander() || (!given.isToken() && ComputerUtilCard.evaluateCreature(given) > 170
                    && (back == null || ComputerUtilCard.evaluateCreature(back) < ComputerUtilCard.evaluateCreature(given)))) {
                return no(AiPlayDecision.CostNotAcceptable);
            }
        }
        return manaIsSpare(ai, sa, sa.getPayCosts().getTotalMana().getCMC()) ? yes() : no(AiPlayDecision.WaitForMain2);
    }

    /** "+1: Attach The Aetherspark to up to one target creature you control. Put a +1/+1 counter on that creature." */
    private static AiAbilityDecision aetherspark(final Player ai, final SpellAbility sa) {
        final Card spark = sa.getHostCard();
        final Card carrier = spark.getEquipping();
        if (carrier != null && carrier.getController() == ai && !carrier.isSick() && spark.getCounters(CounterEnumType.LOYALTY) >= 6
                && ai.getGame().getPhaseHandler().getPhase().isBefore(PhaseType.MAIN2)) {
            return no(AiPlayDecision.WaitForMain2); // it is carried into the attack already: two cards afterwards are worth more than a counter
        }
        sa.resetTargets();
        final CardCollection mine = CardLists.getTargetableCards(ai.getCreaturesInPlay(), sa);
        final CardCollection attackers = CardLists.filter(mine, c -> !c.isSick() && !c.isTapped()
                && !c.hasKeyword(Keyword.DEFENDER));
        final Card best = ComputerUtilCard.getBestCreatureAI(attackers.isEmpty() ? mine : attackers);
        if (best != null) {
            sa.getTargets().add(best);
        }
        return yes();
    }

    /** Selfless Savior: "Sacrifice this creature: another target creature you control gains indestructible." */
    private static boolean savesAnother(final SpellAbility sa) {
        return sa.getApi() == ApiType.Pump && sa.usesTargeting() && "Indestructible".equals(sa.getParam("KW"))
                && sa.getParamOrDefault("ValidTgts", "").contains("YouCtrl") && ComputerUtilCost.isSacrificeSelfCost(sa.getPayCosts());
    }

    private static AiAbilityDecision saveAnother(final Player ai, final SpellAbility sa) {
        final Card host = sa.getHostCard();
        sa.resetTargets();
        final CardCollection lost = Threatened.among(ai, sa, CardLists.getTargetableCards(ai.getCreaturesInPlay(), sa));
        for (final Card c : lost) {
            if (c != host && (c.isCommander() || ComputerUtilCard.evaluateCreature(c) > ComputerUtilCard.evaluateCreature(host) + 30)) {
                sa.getTargets().add(c);
                return yes();
            }
        }
        return no(AiPlayDecision.AnotherTime);
    }

    // -- sweeps of -X/-X ---------------------------------------------------------------------

    private static boolean diesTo(final Card c, final int x) {
        return c.getNetToughness() <= x
                || (ComputerUtilCombat.getDamageToKill(c, false) <= x && !c.hasKeyword(Keyword.INDESTRUCTIBLE));
    }

    /** What the opponents lose to -x/-x on every creature, less what the AI loses. */
    private static int sweepGain(final Player ai, final int x) {
        final CardCollection theirs = CardLists.filter(ai.getOpponents().getCreaturesInPlay(), c -> diesTo(c, x));
        final CardCollection ours = CardLists.filter(ai.getCreaturesInPlay(), c -> diesTo(c, x));
        return ComputerUtilCard.evaluateCreatureList(theirs) - ComputerUtilCard.evaluateCreatureList(ours);
    }

    /**
     * "As an additional cost, pay X life. All creatures get -X/-X." The script does not call it a curse, so the AI
     * took it for a pump of its own creatures: refused almost always, and cast for X = 0 or into its own board when
     * not. X is the least that gains the most.
     */
    private static AiAbilityDecision toxicDeluge(final Player ai, final SpellAbility sa) {
        if (!ownMain(ai)) {
            return no(AiPlayDecision.AnotherTime);
        }
        final boolean desperate = ComputerUtil.aiLifeInDanger(ai, true, 0);
        final int most = Math.min(ai.getLife() - (desperate ? 1 : 5), 13);
        int best = 0;
        int bestGain = 0;
        for (int x = 1; x <= most; x++) {
            final int gain = sweepGain(ai, x) - LIFE_POINT * x;
            if (gain > bestGain) {
                best = x;
                bestGain = gain;
            }
        }
        if (best == 0 || !ai.canPayLife(best, false, sa) || bestGain < (desperate ? 1 : WORTH_A_SWEEP)) {
            return no(AiPlayDecision.CantPlayAi);
        }
        sa.setXManaCostPaid(best);
        return yes();
    }

    /**
     * "{X}{B}{B}. When this enters, each creature gets -X/-X." The AI always paid all its mana for X, so its own board
     * died with the opponent's whenever it had mana to spare, and the card then looked bad. The least X that gains the most.
     */
    private static AiAbilityDecision meathookMassacre(final Player ai, final SpellAbility sa) {
        if (!ownMain(ai)) {
            return no(AiPlayDecision.AnotherTime);
        }
        final int most = ComputerUtilCost.setMaxXValue(sa, ai, false);
        int best = 0;
        int bestGain = 0;
        for (int x = 1; x <= most; x++) {
            final int gain = sweepGain(ai, x);
            if (gain > bestGain) {
                best = x;
                bestGain = gain;
            }
        }
        if (best == 0 || bestGain <= WORTH_A_SWEEP) {
            return no(most <= 0 ? AiPlayDecision.CantAffordX : AiPlayDecision.CantPlayAi);
        }
        sa.setXManaCostPaid(best);
        return yes();
    }

    /**
     * "{X}{W}{W}. You get X energy, then may pay any amount. Destroy each artifact, creature and enchantment with mana
     * value that or less." While it is only thought about no number is chosen yet, so it seemed to destroy nothing.
     */
    private static AiAbilityDecision wrathOfTheSkies(final Player ai, final SpellAbility sa) {
        if (!ownMain(ai)) {
            return no(AiPlayDecision.AnotherTime);
        }
        final int most = Math.max(0, ComputerUtilCost.setMaxXValue(sa, ai, false));
        final int stored = ai.getCounters(CounterEnumType.ENERGY);
        final int best = bestWrath(ai, most + stored);
        if (best < 0 || wrathGain(ai, best) <= WORTH_A_SWEEP) {
            return no(AiPlayDecision.CantPlayAi);
        }
        sa.setXManaCostPaid(Math.max(0, best - stored));
        return yes();
    }

    /** How much energy to pay for Wrath of the Skies with {@code most} at hand, or -1 when no amount is good. */
    static int bestWrath(final Player ai, final int most) {
        int best = -1;
        int bestGain = 0;
        for (int x = 0; x <= most; x++) {
            final int gain = wrathGain(ai, x);
            if (gain > bestGain) {
                best = x;
                bestGain = gain;
            }
        }
        return best;
    }

    private static int wrathGain(final Player ai, final int x) {
        int gain = 0;
        for (final Card c : ai.getGame().getCardsIn(ZoneType.Battlefield)) {
            if (c.getCMC() <= x && (c.isCreature() || c.isArtifact() || c.isEnchantment()) && c.canBeDestroyed()) {
                final int value = c.isCreature() ? ComputerUtilCard.evaluateCreature(c) : c.isToken() ? 40 : 60 + 30 * c.getCMC();
                gain += c.getController().isOpponentOf(ai) ? value : c.getController().equals(ai) ? -value : 0;
            }
        }
        return gain;
    }

    /** "Each player who controls a creature with power 4 or greater draws a card. Then destroy all creatures." */
    private static AiAbilityDecision shatterTheSky(final Player ai) {
        int gain = 0;
        for (final Card c : ai.getGame().getCardsIn(ZoneType.Battlefield)) {
            if (c.isCreature() && c.canBeDestroyed()) {
                gain += (c.getController().equals(ai) ? -1 : 1) * ComputerUtilCard.evaluateCreature(c);
            }
        }
        final boolean danger = ComputerUtil.aiLifeInDanger(ai, true, 0);
        return ownMain(ai) && gain > (danger ? 0 : WORTH_A_SWEEP) ? yes() : no(AiPlayDecision.CantPlayAi);
    }

    // -- drawing -----------------------------------------------------------------------------

    /**
     * "As an additional cost, discard a card. Draw two cards" (Thrill of Possibility, Demand Answers). The AI paid only
     * with a card it had already judged useless, so the card stayed in the hand beside the ones it could not cast.
     */
    private static boolean rummages(final SpellAbility sa) {
        final CostDiscard discard = sa.getApi() == ApiType.Draw && sa.getPayCosts() != null
                ? sa.getPayCosts().getCostPartByType(CostDiscard.class) : null;
        return discard != null && "1".equals(discard.getAmount()) && "Card".equals(discard.getType())
                && !sa.usesTargeting() && "You".equals(sa.getParamOrDefault("Defined", "You"))
                && ("2".equals(sa.getParam("NumCards")) || "3".equals(sa.getParam("NumCards")));
    }

    /** Whenever the mana would go unused: the card given up is one that cannot be cast this turn. */
    private static AiAbilityDecision rummage(final Player ai, final SpellAbility sa) {
        final int others = ai.getCardsIn(ZoneType.Hand).size() - (sa.getHostCard().isInZone(ZoneType.Hand) ? 1 : 0);
        if (others < 1 || ai.getCardsIn(ZoneType.Library).size() < 10) {
            return no(AiPlayDecision.CostNotAcceptable);
        }
        final int available = ComputerUtilMana.getAvailableManaEstimate(ai);
        final boolean allCastable = ai.getCardsIn(ZoneType.Hand).allMatch(c -> c == sa.getHostCard()
                || (c.isPermanent() && !c.isLand() && c.getCMC() <= available));
        final PhaseHandler ph = ai.getGame().getPhaseHandler();
        final boolean moment = ph.is(PhaseType.MAIN2, ai) || (sa.getHostCard().isInstant() && ph.is(PhaseType.END_OF_TURN)
                && ai.equals(ph.getNextTurn()));
        return moment && ai.getGame().getStack().isEmpty() && !allCastable
                && manaIsSpare(ai, sa, sa.getHostCard().getCMC()) ? yes() : no(AiPlayDecision.AnotherTime);
    }

    // -- the graveyard -----------------------------------------------------------------------

    /** "Sacrifice a creature. If you do, return two target creature cards from your graveyard, tapped." */
    private static AiAbilityDecision victimize(final Player ai, final SpellAbility sa) {
        final SpellAbility rise = sa.getSubAbility();
        final CardCollection fodder = CardLists.filter(ai.getCreaturesInPlay(), CardPredicates.canBeSacrificedBy(sa, true));
        if (!ownMain(ai) || rise == null || fodder.isEmpty()) {
            return no(AiPlayDecision.MissingNeededCards);
        }
        rise.resetTargets();
        final CardCollection back = CardLists.filter(ai.getCardsIn(ZoneType.Graveyard), c -> c.isCreature() && rise.canTarget(c));
        if (back.size() < 2) {
            return no(AiPlayDecision.TargetingFailed);
        }
        ComputerUtilCard.sortByEvaluateCreature(back);
        final int gain = ComputerUtilCard.evaluateCreature(back.get(0)) + ComputerUtilCard.evaluateCreature(back.get(1))
                - ComputerUtilCard.evaluateCreature(ComputerUtilCard.getWorstCreatureAI(fodder));
        if (gain < 150) {
            return no(AiPlayDecision.CantPlayAi);
        }
        rise.getTargets().add(back.get(0));
        rise.getTargets().add(back.get(1));
        return yes();
    }

    /** "As an additional cost, sacrifice a creature. Search your library for a card." Worth a small creature. */
    private static AiAbilityDecision diabolicIntent(final Player ai, final SpellAbility sa) {
        final CardCollection fodder = CardLists.filter(ai.getCreaturesInPlay(), CardPredicates.canBeSacrificedBy(sa, false));
        if (!ownMain(ai) || fodder.isEmpty()) {
            return no(AiPlayDecision.CostNotAcceptable);
        }
        final Card worst = ComputerUtilCard.getWorstCreatureAI(fodder);
        if (worst.isCommander() || (!worst.isToken() && ComputerUtilCard.evaluateCreature(worst) > 160)) {
            return no(AiPlayDecision.CostNotAcceptable);
        }
        return yes();
    }

    /** "Choose up to one artifact or creature card in your graveyard. You get EE, then may pay its mana value to return it." */
    private static AiAbilityDecision joltedAwake(final Player ai, final SpellAbility sa) {
        final int energy = ai.getCounters(CounterEnumType.ENERGY) + 2;
        sa.resetTargets();
        final CardCollection back = CardLists.filter(ai.getCardsIn(ZoneType.Graveyard),
                c -> c.getCMC() <= energy && sa.canTarget(c));
        final Card best = ComputerUtilCard.getBestAI(back);
        if (!ownMain(ai) || best == null) {
            return no(AiPlayDecision.TargetingFailed);
        }
        sa.getTargets().add(best);
        return yes();
    }

    /** "Choose target artifact or creature. You get EEEE, then may pay its mana value in energy to gain control of it." */
    private static AiAbilityDecision confiscationCoup(final Player ai, final SpellAbility sa) {
        final SpellAbility gain = sa.getSubAbility();
        if (!ownMain(ai) || gain == null) {
            return no(AiPlayDecision.AnotherTime);
        }
        final int energy = ai.getCounters(CounterEnumType.ENERGY) + 4;
        gain.resetTargets();
        final CardCollection theirs = CardLists.filter(ai.getOpponents().getCardsIn(ZoneType.Battlefield),
                c -> c.getCMC() <= energy && gain.canTarget(c)
                        && (c.isCreature() ? ComputerUtilCard.evaluateCreature(c) >= 170 : c.getCMC() >= 3));
        final Card best = ComputerUtilCard.getBestAI(theirs);
        if (best == null) {
            return no(AiPlayDecision.TargetingFailed);
        }
        gain.getTargets().add(best);
        return yes();
    }

    /**
     * "{X}{W}{W} instant. Return each creature card with mana value X or less from your graveyard to the battlefield.
     * Exile them at the beginning of your next upkeep." They block for a turn, or enter for what they do on entering.
     */
    private static AiAbilityDecision rallyTheAncestors(final Player ai, final SpellAbility sa) {
        final Game game = ai.getGame();
        final PhaseHandler ph = game.getPhaseHandler();
        final boolean surprise = ph.getPlayerTurn().isOpponentOf(ai) && ph.is(PhaseType.COMBAT_DECLARE_ATTACKERS)
                && game.getCombat() != null && !game.getCombat().getAttackersOf(ai).isEmpty();
        if (!game.getStack().isEmpty() || !(surprise || ph.is(PhaseType.MAIN2, ai))) {
            return no(AiPlayDecision.AnotherTime);
        }
        final int most = ComputerUtilCost.setMaxXValue(sa, ai, false);
        int best = -1;
        int bestValue = 0;
        int count = 0;
        for (int x = 0; x <= most; x++) {
            final int limit = x;
            final CardCollection back = CardLists.filter(ai.getCardsIn(ZoneType.Graveyard),
                    c -> c.isCreature() && c.getCMC() <= limit);
            final int value = ComputerUtilCard.evaluateCreatureList(back)
                    + 100 * CardLists.count(back, c -> c.hasETBTrigger(true));
            if (value > bestValue) {
                best = x;
                bestValue = value;
                count = back.size();
            }
        }
        // for one turn only, so it takes a crowd, or fewer when they save the AI
        final int needed = surprise && ComputerUtilCombat.lifeInDanger(ai, game.getCombat()) ? 1 : 3;
        if (best < 0 || count < needed) {
            return no(AiPlayDecision.MissingNeededCards);
        }
        sa.setXManaCostPaid(best);
        return yes();
    }

    // -- the rest ----------------------------------------------------------------------------

    /**
     * "End the turn." In the opponent's upkeep it takes their whole turn from them; later it still answers an attack
     * that would kill, or a spell that costs at least four.
     */
    private static AiAbilityDecision timeStop(final Player ai) {
        final Game game = ai.getGame();
        final PhaseHandler ph = game.getPhaseHandler();
        if (!ph.getPlayerTurn().isOpponentOf(ai)) {
            return no(AiPlayDecision.AnotherTime);
        }
        if (!game.getStack().isEmpty()) {
            final SpellAbility top = game.getStack().peekAbility();
            return top.isSpell() && top.getActivatingPlayer().isOpponentOf(ai) && top.getHostCard().getCMC() >= 4
                    ? yes() : no(AiPlayDecision.AnotherTime);
        }
        if (ph.is(PhaseType.UPKEEP)) {
            return yes();
        }
        final Combat combat = game.getCombat();
        return combat != null && ph.is(PhaseType.COMBAT_DECLARE_BLOCKERS) && ComputerUtilCombat.lifeInDanger(ai, combat)
                ? yes() : no(AiPlayDecision.AnotherTime);
    }

    /** "Draw cards equal to the greatest toughness among creatures you control, then put creatures from your hand into play." */
    private static AiAbilityDecision lastMarchOfTheEnts(final Player ai, final SpellAbility sa) {
        int draw = 0;
        for (final Card c : ai.getCreaturesInPlay()) {
            draw = Math.max(draw, c.getNetToughness());
        }
        if (!ownMain(ai) || draw < 2 || draw >= ai.getCardsIn(ZoneType.Library).size()) {
            return no(AiPlayDecision.MissingNeededCards);
        }
        return yes();
    }

    /** A trampling token as big as the number of instants and sorceries in the graveyard; this one joins them. */
    private static AiAbilityDecision seizeTheStorm(final Player ai) {
        final int size = 1 + CardLists.count(ai.getCardsIn(ZoneType.Graveyard), c -> c.isInstant() || c.isSorcery())
                + CardLists.count(ai.getCardsIn(ZoneType.Exile), c -> c.hasKeyword(Keyword.FLASHBACK));
        if (!ownMain(ai) || size < 3) {
            return no(AiPlayDecision.MissingNeededCards);
        }
        return yes();
    }
}
