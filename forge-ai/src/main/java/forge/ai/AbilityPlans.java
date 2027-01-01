package forge.ai;

import forge.game.cost.CostSacrifice;
import forge.game.combat.Combat;
import java.util.Comparator;
import com.google.common.collect.Lists;
import forge.game.spellability.AbilitySub;
import forge.game.keyword.Keyword;
import forge.game.cost.CostTapType;
import forge.game.combat.CombatUtil;
import forge.game.ability.effects.CharmEffect;
import java.util.List;
import java.util.Locale;
import java.util.stream.StreamSupport;

import forge.game.ability.AbilityUtils;
import forge.game.ability.ApiType;
import forge.game.card.Card;
import forge.game.card.CardCollection;
import forge.game.card.CardLists;
import forge.game.card.CardUtil;
import forge.game.cost.CostExile;
import forge.game.phase.PhaseHandler;
import forge.game.phase.PhaseType;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.zone.ZoneType;

import static forge.ai.TaughtCards.no;
import static forge.ai.TaughtCards.ownMain;
import static forge.ai.TaughtCards.yes;

/**
 * Activated abilities of a kind the AI never used, judged by what the ability does and not by the card's name. Like in
 * {@link TaughtCards}, null means "no opinion", and nothing here may draw from the RNG.
 */
public final class AbilityPlans {
    /** A creature that is worth less than this may be given up for a card of the opponent's hand. */
    private static final int SMALL_CREATURE = 150;

    private AbilityPlans() {
    }

    /**
     * Trumpeting Carnosaur, Basri: a creature that the AI can cast is not thrown away for 3 damage or a card. In response to
     * something and in combat the ability may still be the better half.
     */
    private static boolean betterCast(final Player ai, final SpellAbility sa) {
        final Card host = sa.getHostCard();
        final boolean myTurn = ai.getGame().getPhaseHandler().isPlayerTurn(ai);
        if (!host.isCreature() || !(sa.isCycling() || Trade.isChannel(sa)) || !myTurn && (!quiet(ai) || ai.getGame().getPhaseHandler().inCombat())
                || ai.getCardsIn(ZoneType.Hand).size() > ai.getMaxHandSize() || host.getType().isLegendary() && ai.isCardInPlay(host.getName())) {
            return false;
        }
        for (final SpellAbility spell : host.getSpellAbilities()) {
            if (spell.isSpell() && !spell.isCastFaceDown()) {
                spell.setActivatingPlayer(ai);
                return myTurn ? ComputerUtilCost.canPayCost(spell, ai, false) : ai.getLandsInPlay().size() >= host.getCMC();
            }
        }
        return false;
    }

    static AiAbilityDecision ability(final Player ai, final SpellAbility sa) {
        if (!sa.isActivatedAbility() || sa.isPwAbility()) {
            return null;
        }
        final Card host = sa.getHostCard();
        final boolean fromHand = host.isInZone(ZoneType.Hand);
        if (fromHand && betterCast(ai, sa)) {
            return no(AiPlayDecision.AnotherTime);
        }
        if (fromHand && sa.isCycling()) {
            final AiAbilityDecision land = LastCards.landcycling(ai, sa);
            if (land != null) {
                return land;
            }
        }
        switch (sa.getApi()) {
        case Effect:
            return fromHand && sa.usesTargeting() && exilesItselfFromHand(sa) ? landForNow(ai, sa) : letsAllThrough(sa) ? allThrough(ai, sa)
                    : slipsPastByTapping(sa) ? slipPast(ai, sa) : helpsAnAttack(sa) ? beforeAnAttack(ai) : null;
        case DelayedTrigger:
            return onlyManaOrTap(sa) && "SpellCast".equals(sa.getParam("Mode")) && sa.hasParam("ThisTurn") && makesItUncounterable(sa) ? beforeABigSpell(ai, sa) : null;
        case Token:
            if (!fromHand && onlyManaOrTap(sa) && sa.getParamOrDefault("IsPresent", "").contains("+attacking")) {
                return quiet(ai) && ai.getGame().getPhaseHandler().inCombat() ? yes() : no(AiPlayDecision.AnotherTime); // Goro-Goro: only while it attacks
            }
            return fromHand && !"AlwaysOnDiscard".equals(sa.getParam("AILogic")) ? tokensFromHand(ai, sa) : null;
        case GenericChoice:
            return choiceForUse(ai, sa);
        case PutCounter:
            if (onlyManaOrTap(sa) && "You".equals(sa.getParam("Defined")) && "ENERGY".equals(sa.getParam("CounterType"))) {
                return whenIdle(ai, sa) ? yes() : no(AiPlayDecision.AnotherTime); // Consulate Turret: it looked for a card to put them on
            }
            if (host.isLand() && !fromHand && onlyManaOrTap(sa) && "P1P1".equals(sa.getParam("CounterType")) && sa.getParamOrDefault("ValidTgts", "").contains("ThisTurnEntered")) {
                return manaToSpare(ai) ? aimAtOwnBest(ai, sa) : no(AiPlayDecision.AnotherTime); // Drannith Ruins
            }
            return fromHand && "X".equals(sa.getParam("CounterNum")) && sa.getSubAbility() != null && sa.getSubAbility().getApi() == ApiType.Animate
                    ? landBecomesCreature(ai, sa) : null;
        case Animate:
            return onlyManaOrTap(sa) && "Permanent".equals(sa.getParam("Duration")) && !sa.hasParam("Power") && addsCounter(sa.getSubAbility())
                    ? whenIdle(ai, sa) ? aimAtOwnBest(ai, sa) : no(AiPlayDecision.AnotherTime) : null; // Tyrite Sanctum
        case RemoveFromCombat:
            return onlyManaOrTap(sa) && sa.usesTargeting() ? outOfCombat(ai, sa) : null;
        case Amass:
            return onlyManaOrTap(sa) && "X".equals(sa.getParam("Num")) ? amassX(ai, sa) : null;
        case RollDice:
            return !onlyManaOrTap(sa) ? null : whenIdle(ai, sa) ? yes() : no(AiPlayDecision.AnotherTime);
        case Discard:
            return sacrificesItself(sa) && sa.usesTargeting() ? discardForItself(ai, sa) : null;
        case LoseLife:
            return sacrificesItself(sa) && sa.usesTargeting() ? drainForItself(ai, sa) : null;
        case SetState:
            return sa.usesTargeting() && sa.getParamOrDefault("ValidTgts", "").startsWith("Incubator") ? hatch(ai, sa) : null;
        case ChangeZone:
            if (tokensToSpare(ai, sa) && "Graveyard".equals(sa.getParam("Origin")) && "Hand".equals(sa.getParam("Destination"))) {
                return tokensForACardBack(ai, sa);
            }
            if (onlyManaOrTap(sa) && "Graveyard".equals(sa.getParam("Origin")) && "Exile".equals(sa.getParam("Destination")) && makesACopyOfIt(sa)) {
                return deadForACopy(ai, sa);
            }
            return leavesForAMoment(sa) ? outOfDanger(ai, sa) : !host.isLand() || !sacrificesItself(sa) || fromHand ? null
                    : "Graveyard".equals(sa.getParam("Origin")) ? landForACardBack(ai, sa) : landForACard(ai, sa);
        case Destroy:
        case Charm:
            return host.isCreature() && sacrificesItself(sa) ? destroyForItself(ai, sa) : null;
        case Draw:
            if (tokensToSpare(ai, sa) && !sa.usesTargeting() && "You".equals(sa.getParamOrDefault("Defined", "You"))) {
                return (whenIdle(ai, sa) || quiet(ai) && ai.getGame().getPhaseHandler().is(PhaseType.MAIN2, ai)) && ai.getCardsIn(ZoneType.Library).size() > 5
                        ? yes() : no(AiPlayDecision.AnotherTime); // Peregrin Took
            }
            return sacrificesItself(sa) && !sa.usesTargeting() && "You".equals(sa.getParamOrDefault("Defined", "You")) ? drawForItself(ai, sa) : null;
        case MakeCard:
            return onlyManaOrTap(sa) && "Battlefield".equals(sa.getParam("Zone")) ? whenIdle(ai, sa) || ai.getGame().getPhaseHandler().is(PhaseType.MAIN2, ai)
                    && quiet(ai) ? yes() : no(AiPlayDecision.AnotherTime) : null;
        default:
            return null;
        }
    }

    // -- what they have in common ------------------------------------------------------------

    private static boolean quiet(final Player ai) {
        return ai.getGame().getStack().isEmpty();
    }

    private static boolean sorcerySpeed(final SpellAbility sa) {
        return "True".equals(sa.getParam("SorcerySpeed"));
    }

    /** The end of the opponent's turn, when the mana has no other use, or the second main phase when it has to be the AI's own turn. */
    private static boolean whenIdle(final Player ai, final SpellAbility sa) {
        final PhaseHandler ph = ai.getGame().getPhaseHandler();
        return quiet(ai) && (sorcerySpeed(sa) ? ph.is(PhaseType.MAIN2, ai) : ph.is(PhaseType.END_OF_TURN) && ai.equals(ph.getNextTurn()));
    }

    /** Nothing but mana and tapping, and not free: what is free could be used without end. */
    private static boolean onlyManaOrTap(final SpellAbility sa) {
        return (sa.getPayCosts().hasManaCost() || sa.getPayCosts().hasTapCost()) && sa.getPayCosts().getCostParts().stream().allMatch(p -> p instanceof forge.game.cost.CostPartMana
                || p instanceof forge.game.cost.CostTap);
    }

    private static boolean sacrificesItself(final SpellAbility sa) {
        return ComputerUtilCost.isSacrificeSelfCost(sa.getPayCosts());
    }

    private static boolean exilesItselfFromHand(final SpellAbility sa) {
        return sa.getPayCosts().getCostParts().stream().anyMatch(p -> p instanceof CostExile e && e.payCostFromSource());
    }

    /** The AI will not get to cast it from its hand in the next two turns. */
    private static boolean outOfReach(final Player ai, final Card card) {
        return card.getCMC() > ai.getLandsInPlay().size() + 2;
    }

    /** Transmutation Font: one token or another, for a tap. Polygraph Orb: an opponent loses life or something else. */
    private static AiAbilityDecision choiceForUse(final Player ai, final SpellAbility sa) {
        final boolean forTheAi = onlyManaOrTap(sa) && "You".equals(sa.getParam("Defined")) && sa.getAdditionalAbilityList("Choices").stream()
                .allMatch(c -> c.getApi() == ApiType.Token && c.getParamOrDefault("TokenOwner", "You").equals("You"));
        final boolean atOpponents = "Opponent".equals(sa.getParam("Defined")) && sa.getAdditionalAbilityList("Choices").stream()
                .allMatch(c -> c.getApi() == ApiType.LoseLife || c.getApi() == ApiType.DealDamage);
        return !forTheAi && !atOpponents ? null : whenIdle(ai, sa) ? yes() : no(AiPlayDecision.AnotherTime);
    }

    /** The token it has fewest of, or null when the choice is not between tokens. */
    public static SpellAbility rarestToken(final Player ai, final SpellAbility sa, final List<SpellAbility> choices) {
        if (!AiController.fixesCastVetoes(ai) || !sa.isActivatedAbility() || choices.stream().anyMatch(c -> c.getApi() != ApiType.Token)) {
            return null;
        }
        SpellAbility best = null;
        long fewest = Long.MAX_VALUE;
        for (final SpellAbility c : choices) {
            final String script = c.getParamOrDefault("TokenScript", "");
            final long have = ai.getCardsIn(ZoneType.Battlefield).stream().filter(t -> t.isToken() && StreamSupport.stream(t.getType().getSubtypes().spliterator(), false)
                    .anyMatch(s -> script.contains(s.toLowerCase(Locale.ROOT)))).count();
            if (have < fewest) {
                best = c;
                fewest = have;
            }
        }
        return best;
    }

    // -- from the hand -----------------------------------------------------------------------

    /** Emrakul, the Exigent Doom; Glamorous Outlaw and its cycle: a land makes more mana, and the card can be cast from exile later. */
    private static AiAbilityDecision landForNow(final Player ai, final SpellAbility sa) {
        if (!whenIdle(ai, sa) && !ai.getGame().getPhaseHandler().is(PhaseType.MAIN2, ai) || !quiet(ai)) {
            return no(AiPlayDecision.AnotherTime);
        }
        if (sa.getHostCard().getCMC() <= ai.getLandsInPlay().size()) {
            return no(AiPlayDecision.AnotherTime); // cast it instead
        }
        sa.resetTargets();
        final CardCollection lands = CardLists.filter(CardUtil.getValidCardsToTarget(sa), c -> c.getController().equals(ai));
        final Card land = lands.stream().filter(Card::isBasicLand).findFirst().orElse(lands.isEmpty() ? null : lands.get(0));
        if (land == null) {
            return no(AiPlayDecision.TargetingFailed);
        }
        sa.getTargets().add(land);
        return yes();
    }

    /** Born to Drive: tokens instead of a card that has nothing to do yet. */
    private static AiAbilityDecision tokensFromHand(final Player ai, final SpellAbility sa) {
        if (!whenIdle(ai, sa)) {
            return no(AiPlayDecision.AnotherTime);
        }
        final Card host = sa.getHostCard();
        return outOfReach(ai, host) || host.isAura() && ai.getCreaturesInPlay().isEmpty() ? yes() : no(AiPlayDecision.CantPlayAi);
    }

    /** Roaring Earth: a land becomes a creature for good, big enough to be worth the risk and with lands to spare. */
    private static AiAbilityDecision landBecomesCreature(final Player ai, final SpellAbility sa) {
        if (!whenIdle(ai, sa) || ai.getLandsInPlay().size() < 7) {
            return no(AiPlayDecision.AnotherTime);
        }
        final int most = ComputerUtilCost.setMaxXValue(sa, ai, false);
        sa.resetTargets();
        final CardCollection lands = CardLists.filter(CardUtil.getValidCardsToTarget(sa), c -> c.getController().equals(ai));
        if (most < 4 || lands.isEmpty()) {
            return no(AiPlayDecision.CantAffordX);
        }
        sa.setXManaCostPaid(most);
        sa.getTargets().add(lands.stream().filter(Card::isBasicLand).findFirst().orElse(lands.get(0)));
        return yes();
    }

    // -- a permanent for it ------------------------------------------------------------------

    /** Pilfering Imp, Liliana's Steward: a small creature for a card of the opponent's hand. */
    private static AiAbilityDecision discardForItself(final Player ai, final SpellAbility sa) {
        if (!ownMain(ai) || !quiet(ai)) {
            return no(AiPlayDecision.AnotherTime);
        }
        final Card host = sa.getHostCard();
        if (host.isCreature() && ComputerUtilCard.evaluateCreature(host) > SMALL_CREATURE) {
            return no(AiPlayDecision.CostNotAcceptable);
        }
        sa.resetTargets();
        final boolean aiChooses = sa.getParamOrDefault("Mode", "").endsWith("YouChoose");
        for (final Player opp : ai.getOpponents()) {
            final int cards = opp.getCardsIn(ZoneType.Hand).size();
            // one of many is their worst card, one of two is a good one
            if (sa.canTarget(opp) && cards > 0 && (aiChooses ? cards >= 2 : cards <= 2)) {
                sa.getTargets().add(opp);
                return yes();
            }
        }
        return no(AiPlayDecision.TargetingFailed);
    }

    /** Midnight Snack: when it is the last of their life, or a good part of it. */
    private static AiAbilityDecision drainForItself(final Player ai, final SpellAbility sa) {
        if (!quiet(ai)) {
            return no(AiPlayDecision.AnotherTime);
        }
        sa.resetTargets();
        for (final Player opp : ai.getOpponents()) {
            if (sa.canTarget(opp) && opp.canLoseLife()) {
                sa.getTargets().add(opp);
                final int life = AbilityUtils.calculateAmount(sa.getHostCard(), sa.getParam("LifeAmount"), sa);
                if (life >= opp.getLife() || life >= 5 && !sa.getHostCard().isCreature()) {
                    return yes();
                }
                sa.resetTargets();
            }
        }
        return no(AiPlayDecision.CantPlayAi);
    }

    /** Cankerbloom, Thrashing Brontodon: a small creature for an artifact or an enchantment that is worth more. */
    private static AiAbilityDecision destroyForItself(final Player ai, final SpellAbility sa) {
        final List<? extends SpellAbility> ways = sa.getApi() == ApiType.Charm ? CharmEffect.makePossibleOptions(sa) : List.of(sa);
        SpellAbility best = null;
        Card target = null;
        for (final SpellAbility way : ways) {
            if (way.getApi() != ApiType.Destroy || !way.usesTargeting() || !way.getParam("ValidTgts").matches("(Artifact|Enchantment)[^,]*(,(Artifact|Enchantment)[^,]*)?")) {
                continue;
            }
            way.setActivatingPlayer(ai);
            way.resetTargets();
            for (final Card c : CardUtil.getValidCardsToTarget(way)) {
                if (c.getController().isOpponentOf(ai) && c.canBeDestroyed() && !c.isToken() && (target == null || Trade.value(c) > Trade.value(target))) {
                    target = c;
                    best = way;
                }
            }
        }
        if (best == null) {
            return null;
        }
        final PhaseHandler ph = ai.getGame().getPhaseHandler();
        final boolean lost = !Trade.doomed(ai, sa, List.of(sa.getHostCard())).isEmpty() || !quiet(ai)
                && ComputerUtil.predictThreatenedObjects(ai, sa, true).contains(sa.getHostCard());
        final boolean worthIt = Trade.value(target) >= Trade.value(sa.getHostCard()) + 20 && !sa.getHostCard().isCommander();
        if (!lost && (!worthIt || !quiet(ai) || !ph.is(PhaseType.MAIN2, ai) && !whenIdle(ai, sa))) {
            return null;
        }
        best.getTargets().add(target);
        if (sa.getApi() == ApiType.Charm) {
            sa.setSubAbility(null);
            sa.setChosenList(Lists.newArrayList((AbilitySub) best));
        }
        return yes();
    }

    /** Drix Interlacer: two cards or more for an artifact. Merfolk Windrobber: a card for a small creature, when the hand is empty or it dies. */
    private static AiAbilityDecision drawForItself(final Player ai, final SpellAbility sa) {
        final Card host = sa.getHostCard();
        final int cards = AbilityUtils.calculateAmount(host, sa.getParamOrDefault("NumCards", "1"), sa);
        if (host.isLand() || host.isCommander() || !host.getManaAbilities().isEmpty() || cards < 1 || ai.getCardsIn(ZoneType.Library).size() < cards + 5) {
            return null;
        }
        final boolean now = whenIdle(ai, sa) || quiet(ai) && ai.getGame().getPhaseHandler().is(PhaseType.MAIN2, ai);
        if (host.isCreature()) {
            final boolean lost = !quiet(ai) && ComputerUtil.predictThreatenedObjects(ai, sa, true).contains(host)
                    || !Trade.doomed(ai, sa, List.of(host)).isEmpty();
            return lost || now && ComputerUtilCard.evaluateCreature(host) <= SMALL_CREATURE && !host.isEquipped() && !host.isEnchanted()
                    && (cards >= 2 || ai.getCardsIn(ZoneType.Hand).size() <= 1) ? yes() : null;
        }
        return now && cards >= 2 ? yes() : null;
    }

    /** The whole cost is Foods or Treasures, and the AI has them to spare: no Food while it is short of life, no Treasure it may soon pay with. */
    private static boolean tokensToSpare(final Player ai, final SpellAbility sa) {
        if (sa.getPayCosts().getCostParts().size() != 1 || !(sa.getPayCosts().getCostParts().get(0) instanceof CostSacrifice cost)
                || !cost.getType().equals("Food") && !cost.getType().equals("Treasure")) {
            return false;
        }
        final CardCollection have = CardLists.getValidCards(ai.getCardsIn(ZoneType.Battlefield), cost.getType(), ai, sa.getHostCard(), sa);
        have.removeIf(c -> !c.isToken());
        final boolean food = cost.getType().equals("Food");
        return have.size() >= cost.getAbilityAmount(sa) + (food ? 0 : 2) && (!food || ai.getLife() > 7);
    }

    /** Samwise Gamgee: three Foods for the best card in the graveyard. */
    private static AiAbilityDecision tokensForACardBack(final Player ai, final SpellAbility sa) {
        if (!sa.usesTargeting()) {
            return null;
        }
        if (!whenIdle(ai, sa) && !(quiet(ai) && ai.getGame().getPhaseHandler().is(PhaseType.MAIN2, ai))) {
            return no(AiPlayDecision.AnotherTime);
        }
        sa.resetTargets();
        final Card best = CardUtil.getValidCardsToTarget(sa).stream().filter(c -> c.getOwner().equals(ai) && !c.isLand() && c.getCMC() <= ai.getLandsInPlay().size() + 1)
                .max(Comparator.comparingInt((Card c) -> c.getCMC()).thenComparingInt(c -> -c.getId())).orElse(null);
        if (best == null) {
            return no(AiPlayDecision.TargetingFailed);
        }
        sa.getTargets().add(best);
        return yes();
    }

    private static boolean makesACopyOfIt(final SpellAbility sa) {
        return sa.usesTargeting() && "True".equals(sa.getParam("RememberChanged")) && sa.getParamOrDefault("ValidTgts", "").startsWith("Creature")
                && sa.getSubAbility() != null && sa.getSubAbility().getApi() == ApiType.CopyPermanent && "Remembered".equals(sa.getSubAbility().getParam("Defined"))
                && "You".equals(sa.getSubAbility().getParamOrDefault("Controller", "You"));
    }

    /** Abyssal Harvester: the best creature that died this turn, from either graveyard, when it beats the copy the AI has. */
    private static AiAbilityDecision deadForACopy(final Player ai, final SpellAbility sa) {
        if (!whenIdle(ai, sa) && !(quiet(ai) && ai.getGame().getPhaseHandler().is(PhaseType.MAIN2, ai))) {
            return no(AiPlayDecision.AnotherTime);
        }
        sa.resetTargets();
        final Card best = CardUtil.getValidCardsToTarget(sa).stream().filter(Card::isCreature)
                .max(Comparator.comparingInt((Card c) -> ComputerUtilCard.evaluateCreature(c)).thenComparingInt(c -> -c.getId())).orElse(null);
        final String type = sa.getSubAbility().getParam("AddTypes");
        final int already = type == null ? 0 : ai.getCreaturesInPlay().stream().filter(c -> c.isToken() && c.getType().hasSubtype(type))
                .mapToInt(c -> ComputerUtilCard.evaluateCreature(c)).max().orElse(0);
        if (best == null || ComputerUtilCard.evaluateCreature(best) <= already) {
            return no(AiPlayDecision.TargetingFailed);
        }
        sa.getTargets().add(best);
        return yes();
    }

    /** Axgard Armory, The World Tree: a land that has done its work, for cards from the library. */
    private static AiAbilityDecision landForACard(final Player ai, final SpellAbility sa) {
        final String wanted = sa.getParamOrDefault("ChangeType", "");
        if (!"Library".equals(sa.getParam("Origin")) || sa.usesTargeting() || wanted.contains("Land") || wanted.contains("Basic")
                || sa.getPayCosts().getTotalMana() == null || sa.getPayCosts().getTotalMana().getCMC() < 3) {
            return null;
        }
        if (ai.getLandsInPlay().size() < 6 || !whenIdle(ai, sa) && !ai.getGame().getPhaseHandler().is(PhaseType.MAIN2, ai) || !quiet(ai)) {
            return null;
        }
        final String[] kinds = wanted.replace("EACH ", "").split(" & |,");
        return CardLists.getValidCards(ai.getCardsIn(ZoneType.Library), kinds, ai, sa.getHostCard(), sa).isEmpty() ? null : yes();
    }

    /** Haven of the Spirit Dragon: a land for the best Dragon in the graveyard, once there are lands enough. */
    private static AiAbilityDecision landForACardBack(final Player ai, final SpellAbility sa) {
        if (!sa.usesTargeting() || !"Hand".equals(sa.getParam("Destination")) || ai.getLandsInPlay().size() < 6 || !whenIdle(ai, sa) && !manaToSpare(ai)) {
            return null;
        }
        sa.resetTargets();
        final Card best = CardUtil.getValidCardsToTarget(sa).stream().filter(c -> c.getOwner().equals(ai) && !c.isLand() && c.getCMC() >= 3)
                .max(Comparator.comparingInt((Card c) -> c.getCMC()).thenComparingInt(c -> -c.getId())).orElse(null);
        if (best == null) {
            return null;
        }
        sa.getTargets().add(best);
        return yes();
    }

    // -- the board ---------------------------------------------------------------------------

    private static boolean letsAllThrough(final SpellAbility sa) {
        final String statics = sa.getParam("StaticAbilities");
        if (statics == null || sa.usesTargeting() || statics.contains(",")) {
            return false;
        }
        final String text = sa.getSVar(statics);
        return text.contains("CantBlockBy") && text.contains("ValidAttacker$ Creature.YouCtrl") && !text.contains("ValidBlocker");
    }

    /** Tezzeret's Gatebreaker: nothing can be blocked, in the turn in which that wins. */
    private static AiAbilityDecision allThrough(final Player ai, final SpellAbility sa) {
        final PhaseHandler ph = ai.getGame().getPhaseHandler();
        if (!ph.is(PhaseType.MAIN1, ai) || !quiet(ai)) {
            return no(AiPlayDecision.AnotherTime);
        }
        int damage = 0;
        for (final Card c : ai.getCreaturesInPlay()) {
            damage += c != sa.getHostCard() && ComputerUtilCombat.canAttackNextTurn(c) && !c.isTapped() && !c.isSick() ? Math.max(0, c.getNetCombatDamage()) : 0;
        }
        final int attack = damage;
        return ai.getOpponents().anyMatch(o -> attack >= o.getLife()) ? yes() : no(AiPlayDecision.CantPlayAi);
    }

    private static boolean addsCounter(final SpellAbility sub) {
        return sub != null && sub.getApi() == ApiType.PutCounter && "Targeted".equals(sub.getParam("Defined")) && "P1P1".equals(sub.getParam("CounterType"));
    }

    /** In the second main phase, with no card in hand that the mana could be for. */
    private static boolean manaToSpare(final Player ai) {
        if (!quiet(ai) || !ai.getGame().getPhaseHandler().is(PhaseType.MAIN2, ai)) {
            return false;
        }
        final int mana = ComputerUtilMana.getAvailableManaEstimate(ai);
        return ai.getCardsIn(ZoneType.Hand).stream().allMatch(c -> c.isLand() || c.getCMC() > mana);
    }

    private static AiAbilityDecision aimAtOwnBest(final Player ai, final SpellAbility sa) {
        sa.resetTargets();
        final Card best = CardUtil.getValidCardsToTarget(sa).stream().filter(c -> c.getController().equals(ai) && c.isCreature())
                .max(Comparator.comparingInt((Card c) -> ComputerUtilCard.evaluateCreature(c)).thenComparingInt(c -> -c.getId())).orElse(null);
        if (best == null) {
            return no(AiPlayDecision.TargetingFailed);
        }
        sa.getTargets().add(best);
        return yes();
    }

    /** Labyrinth of Skophos: once blockers are declared, the attacker that would do the most damage leaves the combat. */
    private static AiAbilityDecision outOfCombat(final Player ai, final SpellAbility sa) {
        final PhaseHandler ph = ai.getGame().getPhaseHandler();
        final Combat combat = ai.getGame().getCombat();
        if (combat == null || !quiet(ai) || ph.isPlayerTurn(ai) || !ph.is(PhaseType.COMBAT_DECLARE_BLOCKERS)) {
            return no(AiPlayDecision.AnotherTime);
        }
        sa.resetTargets();
        final Card worst = CardUtil.getValidCardsToTarget(sa).stream().filter(c -> c.getController().isOpponentOf(ai) && combat.isUnblocked(c)
                && ai.equals(combat.getDefenderPlayerByAttacker(c)) && (c.getNetCombatDamage() >= 3 || c.getNetCombatDamage() >= ai.getLife()))
                .max(Comparator.comparingInt((Card c) -> c.getNetCombatDamage()).thenComparingInt(c -> -c.getId())).orElse(null);
        if (worst == null) {
            return no(AiPlayDecision.TargetingFailed);
        }
        sa.getTargets().add(worst);
        return yes();
    }

    /** Barad-dur: as large an Army as the mana that is left allows. */
    private static AiAbilityDecision amassX(final Player ai, final SpellAbility sa) {
        if (!whenIdle(ai, sa) && !manaToSpare(ai)) {
            return no(AiPlayDecision.AnotherTime);
        }
        final int most = ComputerUtilCost.setMaxXValue(sa, ai, false);
        if (most < 1) {
            return no(AiPlayDecision.CantAffordX);
        }
        sa.setXManaCostPaid(most);
        return yes();
    }

    /** Dalkovan Encampment: "whenever you attack this turn, create two Warriors that are tapped and attacking". */
    private static boolean helpsAnAttack(final SpellAbility sa) {
        final String trigger = sa.hasParam("Triggers") ? sa.getSVar(sa.getParam("Triggers")) : "";
        return onlyManaOrTap(sa) && trigger.contains("Mode$ AttackersDeclared") && trigger.contains("AttackingPlayer$ You");
    }

    private static AiAbilityDecision beforeAnAttack(final Player ai) {
        return quiet(ai) && ai.getGame().getPhaseHandler().is(PhaseType.MAIN1, ai)
                && ai.getCreaturesInPlay().anyMatch(c -> c.isUntapped() && ComputerUtilCard.doesCreatureAttackAI(ai, c)) ? yes() : no(AiPlayDecision.AnotherTime);
    }

    /** Mistrise Village: "the next spell you cast this turn can't be countered". */
    private static boolean makesItUncounterable(final SpellAbility sa) {
        final String then = sa.getSVar(sa.getParamOrDefault("Execute", ""));
        final int at = then.indexOf("ReplacementEffects$ ");
        return at >= 0 && sa.getSVar(then.substring(at + 20).split(" ")[0]).startsWith("Event$ Counter");
    }

    /** With a big spell to cast next, and an opponent who has blue mana and a card left to counter it with. */
    private static AiAbilityDecision beforeABigSpell(final Player ai, final SpellAbility sa) {
        if (!quiet(ai) || !ownMain(ai)) {
            return no(AiPlayDecision.AnotherTime);
        }
        boolean couldCounter = false;
        for (final Player opponent : ai.getOpponents()) {
            final CardCollection open = CardLists.filter(opponent.getLandsInPlay(), Card::isUntapped);
            couldCounter |= open.size() >= 2 && !opponent.getCardsIn(ZoneType.Hand).isEmpty()
                    && open.anyMatch(land -> land.getManaAbilities().anyMatch(m -> m.canProduce("U")));
        }
        final int left = ComputerUtilMana.getAvailableManaEstimate(ai, true) - sa.getPayCosts().getTotalMana().getCMC() - 1;
        return couldCounter && ai.getCardsIn(ZoneType.Hand).anyMatch(c -> !c.isLand() && c.getCMC() >= 4 && c.getCMC() <= left && c.getFirstSpellAbility() != null
                && ComputerUtilCost.canPayCost(c.getFirstSpellAbility(), ai, false)) ? yes() : no(AiPlayDecision.AnotherTime);
    }

    private static boolean slipsPastByTapping(final SpellAbility sa) {
        final String statics = sa.getParam("StaticAbilities");
        return statics != null && !sa.usesTargeting() && "Self".equals(sa.getParam("RememberObjects")) && sa.getSVar(statics).contains("CantBlockBy")
                && sa.getHostCard().isCreature() && sa.getPayCosts().hasSpecificCostType(CostTapType.class);
    }

    /** Sure-Footed Infiltrator: another creature taps, one that will not attack anyway, and this one cannot be blocked. */
    private static AiAbilityDecision slipPast(final Player ai, final SpellAbility sa) {
        final Card host = sa.getHostCard();
        if (!ai.getGame().getPhaseHandler().is(PhaseType.MAIN1, ai) || !quiet(ai) || sa.getActivationsThisTurn() > 0) {
            return no(AiPlayDecision.AnotherTime);
        }
        final boolean blockers = ai.getOpponents().anyMatch(o -> o.getCreaturesInPlay().anyMatch(c -> c.isUntapped() && CombatUtil.canBlock(host, c)));
        final boolean helper = ai.getCreaturesInPlay().stream().filter(c -> c != host && c.isUntapped() && !CombatUtil.canAttack(c) && !c.hasKeyword(Keyword.DEFENDER)
                && c.isValid(sa.getPayCosts().getCostPartByType(CostTapType.class).getType().split(";"), ai, host, sa)).count() > 0;
        return blockers && helper && CombatUtil.canAttack(host) ? yes() : no(AiPlayDecision.CantPlayAi);
    }

    /** Progenitor Exarch, Elvish Vatkeeper: the Incubator with the most counters becomes a creature. */
    private static AiAbilityDecision hatch(final Player ai, final SpellAbility sa) {
        if (!whenIdle(ai, sa) && !ai.getGame().getPhaseHandler().is(PhaseType.MAIN2, ai) || !quiet(ai)) {
            return no(AiPlayDecision.AnotherTime);
        }
        sa.resetTargets();
        final Card egg = CardUtil.getValidCardsToTarget(sa).stream().filter(c -> c.getController().equals(ai) && !c.isCreature() && c.getNumAllCounters() > 0)
                .max((a, b) -> Integer.compare(a.getNumAllCounters(), b.getNumAllCounters())).orElse(null);
        if (egg == null) {
            return no(AiPlayDecision.TargetingFailed);
        }
        sa.getTargets().add(egg);
        return yes();
    }

    private static boolean leavesForAMoment(final SpellAbility sa) {
        return "Self".equals(sa.getParam("Defined")) && "Battlefield".equals(sa.getParam("Origin")) && "Exile".equals(sa.getParam("Destination"))
                && !sa.usesTargeting() && sa.getSubAbility() != null && sa.getSubAbility().getApi() == ApiType.DelayedTrigger;
    }

    /** Nezahal: gone until the end of the turn, when something would destroy or exile it. */
    private static AiAbilityDecision outOfDanger(final Player ai, final SpellAbility sa) {
        return !quiet(ai) && ComputerUtil.predictThreatenedObjects(ai, sa, true).contains(sa.getHostCard()) ? yes() : null;
    }
}
