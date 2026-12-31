package forge.ai;

import forge.ai.ability.Threatened;
import forge.game.ability.AbilityUtils;
import forge.game.ability.ApiType;
import forge.game.card.Card;
import forge.game.card.CardCollection;
import forge.game.card.CardLists;
import forge.game.card.CardUtil;
import forge.game.card.CounterEnumType;
import forge.game.combat.Combat;
import forge.game.cost.Cost;
import forge.game.cost.CostBlight;
import forge.game.cost.CostExile;
import forge.game.cost.CostPartMana;
import forge.game.cost.CostPayLife;
import forge.game.cost.CostReveal;
import forge.game.cost.CostTap;
import forge.game.keyword.Keyword;
import forge.game.phase.PhaseHandler;
import forge.game.phase.PhaseType;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.zone.ZoneType;

import java.util.List;

import static forge.ai.TaughtCards.manaIsSpare;
import static forge.ai.TaughtCards.no;
import static forge.ai.TaughtCards.ownMain;
import static forge.ai.TaughtCards.yes;

/**
 * More of {@link TaughtCards}: abilities and spells recognised by what they do. Like there, null means "no opinion", and
 * nothing here may draw from the RNG.
 */
public final class MoreTaughtCards {
    private MoreTaughtCards() {
    }

    static AiAbilityDecision spell(final Player ai, final SpellAbility sa) {
        if (drawsForBoth(sa)) {
            return drawForBoth(ai, sa);
        }
        if (destroysByManaValue(sa)) {
            return destroyByManaValue(ai, sa);
        }
        if (returnsSeveral(sa)) {
            return returnSeveral(ai, sa);
        }
        return null;
    }

    static AiAbilityDecision ability(final Player ai, final SpellAbility sa) {
        if (drawsForBoth(sa)) {
            return drawForBoth(ai, sa);
        }
        if (destroysByManaValue(sa)) {
            return destroyByManaValue(ai, sa);
        }
        if (savesAll(sa)) {
            return saveAll(ai, sa);
        }
        if (removesEnchanted(sa)) {
            return removeEnchanted(ai, sa);
        }
        if (leavesCounters(sa)) {
            return leaveCounters(ai, sa);
        }
        if (untapsAnother(sa)) {
            return untapAnother(ai, sa);
        }
        switch (sa.getHostCard().getName()) {
        case "Golden Guardian":
            return sa.getApi() == ApiType.Fight ? goldenGuardian(ai, sa) : null;
        case "Gix, Yawgmoth Praetor":
            return sa.getApi() == ApiType.Dig ? gix(ai, sa) : null;
        case "Touch the Spirit Realm":
            return sa.getApi() == ApiType.ChangeZone ? briefExile(ai, sa) : null;
        case "Case of the Uneaten Feast":
            return sa.getApi() == ApiType.Animate ? uneatenFeast(ai, sa) : null;
        case "Sundial of the Infinite":
            return sa.getApi() == ApiType.EndTurn ? sundial(ai) : null;
        case "Rydia, Summoner of Mist":
            return sa.getApi() == ApiType.ChangeZone ? rydia(ai, sa) : null;
        default:
            return null;
        }
    }

    private static int value(final Card c) {
        return c.isCreature() ? ComputerUtilCard.evaluateCreature(c) : c.isToken() ? 40 : c.isLand() ? 100 : 60 + 30 * c.getCMC();
    }

    private static boolean endOfTheirTurn(final Player ai) {
        final PhaseHandler ph = ai.getGame().getPhaseHandler();
        return ph.is(PhaseType.END_OF_TURN) && ai.equals(ph.getNextTurn());
    }

    private static boolean quiet(final Player ai) {
        return ai.getGame().getStack().isEmpty();
    }

    private static int mana(final SpellAbility sa) {
        return sa.getPayCosts().getTotalMana() == null ? 0 : sa.getPayCosts().getTotalMana().getCMC();
    }

    // -- a card for both players -------------------------------------------------------------

    /** Loran, Commander Riker, Secret Rendezvous: "you and target opponent each draw". */
    private static boolean drawsForBoth(final SpellAbility sa) {
        return sa.getApi() == ApiType.Draw && sa.usesTargeting() && "TargetedAndYou".equals(sa.getParam("Defined"));
    }

    /** The AI is the first to play with its cards: good when its hand runs out while its board is no worse, or theirs is full. */
    private static AiAbilityDecision drawForBoth(final Player ai, final SpellAbility sa) {
        final Player opp = ai.getWeakestOpponent();
        if (!ownMain(ai) || !quiet(ai) || opp == null || !sa.canTarget(opp)) {
            return no(AiPlayDecision.AnotherTime);
        }
        final int hand = ai.getCardsIn(ZoneType.Hand).size() - (sa.getHostCard().isInZone(ZoneType.Hand) ? 1 : 0);
        final boolean ahead = ComputerUtilCard.evaluateCreatureList(ai.getCreaturesInPlay())
                >= ComputerUtilCard.evaluateCreatureList(opp.getCreaturesInPlay());
        if (ai.getCardsIn(ZoneType.Library).size() < 8 || hand > 3 || !(ahead || opp.getCardsIn(ZoneType.Hand).size() >= 6)
                || !manaIsSpare(ai, sa, mana(sa))) {
            return no(AiPlayDecision.CantPlayAi);
        }
        sa.resetTargets();
        sa.getTargets().add(opp);
        return yes();
    }

    // -- destroy by mana value ---------------------------------------------------------------

    /** Dauntless Dismantler, Vicious Rivalry, Karn's Sylex, Meltdown: the X the AI pays chooses what is destroyed. */
    private static boolean destroysByManaValue(final SpellAbility sa) {
        return sa.getApi() == ApiType.DestroyAll && !sa.usesTargeting() && "Count$xPaid".equals(sa.getSVar("X"))
                && sa.getParamOrDefault("ValidCards", "").matches("[^,]*cmc(EQ|LE)X(,[^,]*cmc(EQ|LE)X)*");
    }

    private static AiAbilityDecision destroyByManaValue(final Player ai, final SpellAbility sa) {
        if (!ownMain(ai) || !quiet(ai)) {
            return no(AiPlayDecision.AnotherTime);
        }
        final Card host = sa.getHostCard();
        final Cost cost = sa.getPayCosts();
        final CostPayLife life = cost.getCostPartByType(CostPayLife.class);
        final boolean paysLife = life != null && "X".equals(life.getAmount());
        final int most = paysLife ? ai.getLife() - 6 : ComputerUtilCost.setMaxXValue(sa, ai, false);
        final boolean orLess = sa.getParam("ValidCards").contains("cmcLEX");
        final String[] valid = sa.getParam("ValidCards").replaceAll("[.+]cmc(EQ|LE)X", "").split(",");
        final CardCollection hit = CardLists.filter(CardLists.getValidCards(ai.getGame().getCardsIn(ZoneType.Battlefield), valid, ai, host, sa),
                c -> c != host && c.canBeDestroyed());
        int best = -1;
        int bestGain = 0;
        for (int x = 0; x <= most; x++) {
            int gain = paysLife ? -12 * x : 0;
            for (final Card c : hit) {
                if (c.getCMC() == x || (orLess && c.getCMC() < x)) {
                    gain += c.getController().isOpponentOf(ai) ? value(c) : -value(c);
                }
            }
            if (gain > bestGain) {
                best = x;
                bestGain = gain;
            }
        }
        final boolean losesHost = ComputerUtilCost.isSacrificeSelfCost(cost) || cost.hasSpecificCostType(CostExile.class);
        final int price = sa.isSpell() ? (host.getCMC() >= 4 ? TaughtCards.WORTH_A_SWEEP : 120) : losesHost ? value(host) + 60 : 60;
        if (best < 0 || bestGain < price) {
            return no(AiPlayDecision.CantPlayAi);
        }
        sa.setXManaCostPaid(best);
        return yes();
    }

    // -- saving the board --------------------------------------------------------------------

    /** Boromir, Selfless Spirit, Spectacular Spider-Man: "sacrifice this: creatures you control gain indestructible". */
    private static boolean savesAll(final SpellAbility sa) {
        return sa.getApi() == ApiType.PumpAll && !sa.isPwAbility() && sa.getParamOrDefault("KW", "").contains("Indestructible")
                && sa.getParamOrDefault("ValidCards", "").contains("YouCtrl")
                && (ComputerUtilCost.isSacrificeSelfCost(sa.getPayCosts()) || sa.getPayCosts().hasSpecificCostType(CostExile.class));
    }

    /** When what would be destroyed is worth more than the card given up for it. */
    private static AiAbilityDecision saveAll(final Player ai, final SpellAbility sa) {
        final Card host = sa.getHostCard();
        final PhaseType phase = ai.getGame().getPhaseHandler().getPhase();
        if (quiet(ai) && (phase == PhaseType.COMBAT_DAMAGE || phase == PhaseType.COMBAT_END)) {
            return no(AiPlayDecision.AnotherTime); // the damage has been dealt: whoever is left has survived it
        }
        final CardCollection others = CardLists.getValidCards(ai.getCardsIn(ZoneType.Battlefield), sa.getParam("ValidCards").split(","), ai, host, sa);
        others.remove(host);
        int saved = 0;
        for (final Card c : Threatened.among(ai, sa, others)) {
            saved += value(c) + (c.isCommander() ? 100 : 0);
        }
        final boolean lostAnyway = !Threatened.among(ai, null, new CardCollection(host)).isEmpty();
        return saved > (lostAnyway ? 0 : value(host) + 40) ? yes() : no(AiPlayDecision.AnotherTime);
    }

    // -- Auras -------------------------------------------------------------------------------

    /** Cooped Up, Watery Grasp, Dreadful Apathy: pay to get rid of the creature that the Aura already holds. */
    private static boolean removesEnchanted(final SpellAbility sa) {
        return sa.getApi() == ApiType.ChangeZone && !sa.usesTargeting() && "Enchanted".equals(sa.getParam("Defined"))
                && "Battlefield".equals(sa.getParam("Origin")) && !"Battlefield".equals(sa.getParam("Destination"))
                && !"Hand".equals(sa.getParam("Destination")) && !sa.getPayCosts().hasSpecificCostType(CostBlight.class);
    }

    private static AiAbilityDecision removeEnchanted(final Player ai, final SpellAbility sa) {
        final Card held = sa.getHostCard().getEnchantingCard();
        if (held == null || !held.getController().isOpponentOf(ai) || !quiet(ai)) {
            return no(AiPlayDecision.CantPlayAi);
        }
        final boolean sorcery = sa.getRestrictions().isSorcerySpeed() || sa.hasParam("PlayerTurn");
        if (!(ai.getGame().getPhaseHandler().is(PhaseType.MAIN2, ai) || (!sorcery && endOfTheirTurn(ai)))
                || !manaIsSpare(ai, sa, Math.max(3, mana(sa)))) {
            return no(AiPlayDecision.AnotherTime);
        }
        return yes();
    }

    // -- counters for a card that has done its work ------------------------------------------

    /** Ecologist's Terrarium, Elvenking's Halls, Captivating Cave: "sacrifice this: put +1/+1 counters on target creature". */
    private static boolean leavesCounters(final SpellAbility sa) {
        return sa.getApi() == ApiType.PutCounter && sa.usesTargeting() && "P1P1".equals(sa.getParam("CounterType"))
                && !sa.getHostCard().isCreature() && ComputerUtilCost.isSacrificeSelfCost(sa.getPayCosts())
                && sa.getSubAbility() == null && !sa.hasParam("Activation");
    }

    /** With mana to spare; a land only when there are more than enough of them. */
    private static AiAbilityDecision leaveCounters(final Player ai, final SpellAbility sa) {
        final Card host = sa.getHostCard();
        if (!ownMain(ai) || !quiet(ai) || !manaIsSpare(ai, sa, mana(sa) + 1)
                || (!host.getManaAbilities().isEmpty() && ai.getLandsInPlay().size() < 8)) {
            return no(AiPlayDecision.AnotherTime);
        }
        sa.resetTargets();
        final CardCollection own = CardLists.filter(CardUtil.getValidCardsToTarget(sa), c -> c.isCreature() && c.getController().equals(ai));
        ComputerUtilCard.sortByEvaluateCreature(own);
        for (final Card c : own) {
            if (sa.canAddMoreTarget() && sa.canTarget(c)) {
                sa.getTargets().add(c);
            }
        }
        return sa.getTargets().isEmpty() ? no(AiPlayDecision.TargetingFailed) : yes();
    }

    // -- haste -------------------------------------------------------------------------------

    /**
     * Whether a creature in the hand could attack this turn, because it or something in play has an ability that gives it
     * haste and there is mana for both. The AI cast it after the attack, where haste is worth nothing.
     */
    static boolean canGetHaste(final Player ai, final Card card) {
        if (!card.isCreature() || card.getNetPower() < 2 || !ai.getGame().getPhaseHandler().is(PhaseType.MAIN1, ai)) {
            return false;
        }
        final int left = ComputerUtilMana.getAvailableManaEstimate(ai) - card.getCMC();
        boolean given = card.getSpellAbilities().anyMatch(sa -> givesHaste(sa) && !sa.usesTargeting() && !sa.hasParam("ValidCards")
                && !sa.getPayCosts().hasTapCost() && mana(sa) <= left);
        for (final Card c : ai.getCardsIn(ZoneType.Battlefield)) {
            given |= c.getSpellAbilities().anyMatch(sa -> givesHaste(sa) && mana(sa) <= left
                    && !(sa.getPayCosts().hasTapCost() && (c.isTapped() || (c.isCreature() && c.isSick())))
                    && (sa.usesTargeting() ? card.isValid(sa.getTargetRestrictions().getValidTgts(), ai, c, sa)
                    : sa.hasParam("ValidCards") && card.isValid(sa.getParam("ValidCards").split(","), ai, c, sa)));
        }
        return given && !card.hasKeyword(Keyword.DEFENDER);
    }

    private static boolean givesHaste(final SpellAbility sa) {
        return sa.isActivatedAbility() && !sa.isPwAbility() && (sa.getApi() == ApiType.Pump || sa.getApi() == ApiType.PumpAll)
                && sa.getParamOrDefault("KW", "").contains("Haste")
                && sa.getPayCosts().getCostParts().stream().allMatch(p -> p instanceof CostPartMana || p instanceof CostTap);
    }

    // -- from the graveyard ------------------------------------------------------------------

    /** Scout for Survivors, Patch Up: up to three creature cards with total mana value 3 or less. */
    private static boolean returnsSeveral(final SpellAbility sa) {
        return sa.getApi() == ApiType.ChangeZone && sa.usesTargeting() && sa.getParamOrDefault("MaxTotalTargetCMC", "").matches("[0-9]+")
                && "Graveyard".equals(sa.getParam("Origin")) && "Battlefield".equals(sa.getParam("Destination"));
    }

    private static AiAbilityDecision returnSeveral(final Player ai, final SpellAbility sa) {
        if (!ownMain(ai) || !quiet(ai)) {
            return no(AiPlayDecision.AnotherTime);
        }
        sa.resetTargets();
        final int limit = Integer.parseInt(sa.getParam("MaxTotalTargetCMC"));
        final CardCollection cards = CardLists.filter(ai.getCardsIn(ZoneType.Graveyard),
                c -> c.isCreature() && c.getCMC() <= limit && sa.canTarget(c));
        ComputerUtilCard.sortByEvaluateCreature(cards);
        final CardCollection few = new CardCollection(cards.subList(0, Math.min(12, cards.size())));
        final CardCollection best = pick(few, 0, limit, sa.getMaxTargets());
        if (best.isEmpty() || (best.size() == 1 && ComputerUtilCard.evaluateCreature(best.get(0)) < 150)) {
            return no(AiPlayDecision.TargetingFailed);
        }
        for (final Card c : best) {
            sa.getTargets().add(c);
        }
        return sa.isTargetNumberValid() ? yes() : no(AiPlayDecision.TargetingFailed);
    }

    /** The best of them that fit under the limit together. */
    private static CardCollection pick(final List<Card> cards, final int from, final int limit, final int most) {
        CardCollection best = new CardCollection();
        if (most <= 0) {
            return best;
        }
        for (int i = from; i < cards.size(); i++) {
            final Card c = cards.get(i);
            if (c.getCMC() > limit) {
                continue;
            }
            final CardCollection with = pick(cards, i + 1, limit - c.getCMC(), most - 1);
            with.add(c);
            if (ComputerUtilCard.evaluateCreatureList(with) > ComputerUtilCard.evaluateCreatureList(best)) {
                best = with;
            }
        }
        return best;
    }

    /** "Choose up to two target permanent cards in your graveyard that were put there from the battlefield this turn. Return them." */
    static AiAbilityDecision broughtBack(final Player ai, final SpellAbility sa) {
        final PhaseHandler ph = ai.getGame().getPhaseHandler();
        final boolean late = ph.is(PhaseType.END_OF_TURN);
        if (!quiet(ai) || !(late || ph.is(PhaseType.MAIN2) || ph.is(PhaseType.COMBAT_END))) {
            return no(AiPlayDecision.AnotherTime);
        }
        sa.resetTargets();
        final CardCollection cards = CardLists.filter(CardUtil.getValidCardsToTarget(sa), c -> c.getOwner().equals(ai));
        int total = 0;
        while (sa.canAddMoreTarget() && !cards.isEmpty()) {
            Card best = cards.get(0);
            for (final Card c : cards) {
                best = value(c) > value(best) ? c : best;
            }
            cards.remove(best);
            sa.getTargets().add(best);
            total += value(best);
        }
        return total >= (late ? 100 : 250) ? yes() : no(AiPlayDecision.TargetingFailed);
    }

    /** "{X}{W}{W}. Gain X life, create X 1/1 Mites. If X is 5 or more, destroy all other creatures." */
    static AiAbilityDecision whiteSunsTwilight(final Player ai, final SpellAbility sa) {
        if (!ai.getGame().getPhaseHandler().is(PhaseType.MAIN2, ai) || !quiet(ai)) {
            return no(AiPlayDecision.AnotherTime);
        }
        final int most = ComputerUtilCost.setMaxXValue(sa, ai, false);
        int sweep = 0;
        for (final Card c : ai.getGame().getCardsIn(ZoneType.Battlefield)) {
            if (c.isCreature() && c.canBeDestroyed()) {
                sweep += c.getController().isOpponentOf(ai) ? value(c) : -value(c);
            }
        }
        final int x = most >= 5 && sweep > 0 ? most : Math.min(4, most);
        if (x < 3) {
            return no(AiPlayDecision.CantAffordX);
        }
        sa.setXManaCostPaid(x);
        return yes();
    }

    /** "Draw a card if an opponent has cast a blue or black spell this turn", when nothing needed protecting. Else null. */
    static AiAbilityDecision veilOfSummer(final Player ai, final SpellAbility sa) {
        final PhaseHandler ph = ai.getGame().getPhaseHandler();
        final boolean draws = AbilityUtils.calculateAmount(sa.getHostCard(), sa.getParam("ConditionCheckSVar"), sa) > 0;
        return draws && quiet(ai) && (ph.is(PhaseType.END_OF_TURN) || (ph.is(PhaseType.MAIN2) && ph.isPlayerTurn(ai)))
                && manaIsSpare(ai, sa, 1) ? yes() : null;
    }

    // -- untapping ---------------------------------------------------------------------------

    /** Formidable Speaker, Minamo, Saryth: "{1}, {T}: untap another target permanent". */
    private static boolean untapsAnother(final SpellAbility sa) {
        return sa.getApi() == ApiType.Untap && sa.usesTargeting() && !sa.isPwAbility() && !sa.isCurse() && mana(sa) > 0
                && sa.getPayCosts().hasTapCost() && sa.getMaxTargets() == 1 && sa.getSubAbility() == null;
    }

    /** A creature that has attacked can block again. Null when there is none, for whatever else the ability is good for. */
    private static AiAbilityDecision untapAnother(final Player ai, final SpellAbility sa) {
        final PhaseHandler ph = ai.getGame().getPhaseHandler();
        final boolean attacked = ph.is(PhaseType.COMBAT_DECLARE_ATTACKERS) && !ph.isPlayerTurn(ai);
        if (!quiet(ai) || !(attacked || (ph.is(PhaseType.MAIN2, ai) && manaIsSpare(ai, sa, mana(sa))))) {
            return null;
        }
        final Card host = sa.getHostCard();
        final int least = host.isCreature() ? Math.max(120, ComputerUtilCard.evaluateCreature(host) + 1) : 120;
        final CardCollection own = CardLists.filter(CardUtil.getValidCardsToTarget(sa), c -> c.isCreature() && c.isTapped()
                && c.getController().equals(ai) && c != host && c.getCounters(CounterEnumType.STUN) == 0
                && !c.hasKeyword("CARDNAME can't block.") && ComputerUtilCard.evaluateCreature(c) >= least);
        final Card best = ComputerUtilCard.getBestCreatureAI(own);
        if (best == null) {
            return null;
        }
        sa.resetTargets();
        sa.getTargets().add(best);
        return yes();
    }

    // -- the end of the turn -----------------------------------------------------------------

    /** "End the turn. At the beginning of your next end step, you lose the game": one more turn, instead of none. */
    static AiAbilityDecision gloriousEnd(final Player ai) {
        final PhaseHandler ph = ai.getGame().getPhaseHandler();
        final Combat combat = ai.getGame().getCombat();
        return combat != null && !ph.isPlayerTurn(ai) && ph.is(PhaseType.COMBAT_DECLARE_BLOCKERS)
                && ComputerUtilCombat.lifeThatWouldRemain(ai, combat) <= 0 ? yes() : no(AiPlayDecision.AnotherTime);
    }

    /** "{1}, {T}: end the turn. Activate only during your turn": after the attack it answers any spell of the opponent's. */
    private static AiAbilityDecision sundial(final Player ai) {
        final PhaseHandler ph = ai.getGame().getPhaseHandler();
        final SpellAbility theirs = quiet(ai) ? null : ai.getGame().getStack().peekAbility();
        return theirs != null && theirs.isSpell() && theirs.getActivatingPlayer().isOpponentOf(ai) && ph.isPlayerTurn(ai)
                && ph.getPhase().isAfter(PhaseType.COMBAT_END) ? yes() : no(AiPlayDecision.AnotherTime);
    }

    // -- a cost that shows a card ------------------------------------------------------------

    /** Dragon's Fire: the damage is the power of the Dragon shown, so it was 0 as long as none had been. */
    public static boolean showsPower(final SpellAbility sa) {
        return "RevealedCards$CardPower".equals(sa.getSVar("X"));
    }

    /** The power of the card the AI would show, which AiCostDecision picks; 0 when it has none it would show. */
    public static int powerShown(final Player ai, final SpellAbility sa) {
        final CostReveal cost = sa.getPayCosts().getCostPartByType(CostReveal.class);
        if (cost == null) {
            return 0;
        }
        final CardCollection cards = CardLists.filter(CardLists.getValidCards(ai.getCardsIn(cost.getRevealFrom()),
                cost.getType().split(";"), ai, sa.getHostCard(), sa), c -> c.getNetPower() >= 4);
        final Card shown = ComputerUtilCard.getBestCreatureAI(cards);
        return shown == null ? 0 : shown.getNetPower();
    }

    // -- one card each -----------------------------------------------------------------------

    /** "Exile target artifact or creature. Return it at the beginning of the next end step", from the hand for {1}{W}. */
    private static AiAbilityDecision briefExile(final Player ai, final SpellAbility sa) {
        final PhaseHandler ph = ai.getGame().getPhaseHandler();
        final Combat combat = ai.getGame().getCombat();
        final boolean attacked = combat != null && !ph.isPlayerTurn(ai) && ph.is(PhaseType.COMBAT_DECLARE_ATTACKERS) && quiet(ai);
        final boolean dying = attacked && ComputerUtilCombat.lifeThatWouldRemain(ai, combat) <= 0;
        final CardCollection own = Threatened.among(ai, sa, CardLists.filter(ai.getCardsIn(ZoneType.Battlefield), c -> !c.isToken()));
        Card best = null;
        int most = 150; // the card is worth keeping for its three mana
        for (final Card c : CardUtil.getValidCardsToTarget(sa)) {
            int gain = 0;
            if (c.getController().isOpponentOf(ai)) {
                if (c.isToken() && c.isCreature()) {
                    gain = value(c); // it does not come back
                } else if (dying && combat.isAttacking(c, ai)) {
                    gain = 200 + 20 * c.getNetCombatDamage();
                }
            } else if (own.contains(c) && c.getOwner().equals(ai)) {
                gain = value(c);
            }
            if (gain > most) {
                best = c;
                most = gain;
            }
        }
        if (best == null) {
            return no(AiPlayDecision.TargetingFailed);
        }
        sa.resetTargets();
        sa.getTargets().add(best);
        return yes();
    }

    /** Solved, "sacrifice this: creature cards in your graveyard may be cast this turn": when there is mana for good ones. */
    private static AiAbilityDecision uneatenFeast(final Player ai, final SpellAbility sa) {
        if (!ownMain(ai) || !quiet(ai)) {
            return no(AiPlayDecision.AnotherTime);
        }
        final int mana = ComputerUtilMana.getAvailableManaEstimate(ai);
        final int dead = spends(CardLists.filter(ai.getCardsIn(ZoneType.Graveyard), c -> c.isCreature() && !c.isLand()), mana);
        final int hand = spends(CardLists.filter(ai.getCardsIn(ZoneType.Hand), c -> c.isPermanent() && !c.isLand()), mana);
        return dead >= 3 && dead > hand ? yes() : no(AiPlayDecision.AnotherTime);
    }

    /** How much of this mana these cards would use up, the most expensive first. */
    private static int spends(final CardCollection cards, final int mana) {
        CardLists.sortByCmcDesc(cards);
        int left = mana;
        for (final Card c : cards) {
            left -= c.getCMC() <= left ? c.getCMC() : 0;
        }
        return mana - left;
    }

    /** "{2}: this fights another target creature you control. When it dies this turn, return it transformed", as a land that makes 4/4s. */
    private static AiAbilityDecision goldenGuardian(final Player ai, final SpellAbility sa) {
        final Card host = sa.getHostCard();
        if (!ai.getGame().getPhaseHandler().is(PhaseType.MAIN2, ai) || !quiet(ai) || !host.isTransformable()) {
            return no(AiPlayDecision.AnotherTime);
        }
        final int toKill = ComputerUtilCombat.getDamageToKill(host, false);
        Card best = null;
        int least = Integer.MAX_VALUE;
        for (final Card c : ai.getCreaturesInPlay()) {
            if (c == host || !sa.canTarget(c) || c.getNetPower() < toKill) {
                continue;
            }
            final boolean survives = c.hasKeyword(Keyword.INDESTRUCTIBLE) || ComputerUtilCombat.getDamageToKill(c, false) > host.getNetPower();
            final int price = survives ? 0 : value(c);
            if (price < least) {
                best = c;
                least = price;
            }
        }
        if (best == null || least > 170 || best.isCommander() && least > 0) {
            return no(AiPlayDecision.TargetingFailed);
        }
        sa.resetTargets();
        sa.getTargets().add(best);
        return yes();
    }

    /** "{4}{B}{B}{B}, discard X cards: exile the top X cards of target opponent's library. You may play them for free." */
    private static AiAbilityDecision gix(final Player ai, final SpellAbility sa) {
        final int hand = ai.getCardsIn(ZoneType.Hand).size();
        final Player opp = ai.getWeakestOpponent();
        if (!ownMain(ai) || !quiet(ai) || hand < 2 || opp == null || !sa.canTarget(opp)) {
            return no(AiPlayDecision.AnotherTime);
        }
        sa.resetTargets();
        sa.getTargets().add(opp);
        sa.setXManaCostPaid(Math.min(hand, opp.getCardsIn(ZoneType.Library).size()));
        return yes();
    }

    /** "{X}, {T}: return target Saga card with mana value X from your graveyard to the battlefield": the biggest one. */
    private static AiAbilityDecision rydia(final Player ai, final SpellAbility sa) {
        if (!ownMain(ai) || !quiet(ai)) {
            return no(AiPlayDecision.AnotherTime);
        }
        final int most = ComputerUtilCost.setMaxXValue(sa, ai, false);
        Card best = null;
        for (final Card c : ai.getCardsIn(ZoneType.Graveyard)) {
            if (c.isSaga() && c.getCMC() <= most && (best == null || c.getCMC() > best.getCMC())) {
                best = c;
            }
        }
        if (best == null) {
            return no(AiPlayDecision.TargetingFailed);
        }
        sa.setXManaCostPaid(best.getCMC());
        sa.resetTargets();
        if (!sa.canTarget(best)) {
            return no(AiPlayDecision.TargetingFailed);
        }
        sa.getTargets().add(best);
        return yes();
    }
}
