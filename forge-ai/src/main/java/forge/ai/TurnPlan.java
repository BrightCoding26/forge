package forge.ai;

import forge.game.card.CardLists;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import forge.game.ability.AbilityUtils;
import forge.game.ability.ApiType;
import forge.game.card.Card;
import forge.game.combat.Combat;
import forge.game.cost.Cost;
import forge.game.keyword.Keyword;
import forge.game.phase.PhaseHandler;
import forge.game.phase.PhaseType;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.zone.ZoneType;

/**
 * The mana of the whole turn. Creatures and most other permanents wait for the second main phase, so whatever the AI
 * likes in the first one used to take their mana: it paid five to level up Fighter Class with Isshin and two cheap
 * creatures in hand. Here a play of the first main phase waits when the permanents in hand would use clearly more mana
 * without it. Nothing is lost by that: in the second main phase it is judged again, after them. In the second main phase
 * itself a cheap play waits for a dearer one that it would keep in hand (Artificer's Assistant before Chrome Host
 * Seedshark with three lands), and a dear one for cheaper ones only when it would leave two mana or more unused.
 * Before the first main phase nothing is paid for at all: "before attackers are declared" used to mean the upkeep, in
 * which Thassa tapped a creature for four mana before the AI had seen the card it drew.
 */
final class TurnPlan {
    /** {@link #leastGain} of an effect that is not worth a card: it waits whenever it would keep one in hand. */
    private static final int MINOR = -2;
    private static final Pattern TOKEN_SIZE = Pattern.compile("_(\\d+)_\\d+");

    private TurnPlan() {
    }

    /** What the AI said of a spell in its second main phase: no mana is kept for a card that it turned down for another reason than the mana. */
    static void remember(final Set<Integer> turnedDown, final SpellAbility spell, final AiPlayDecision opinion) {
        if (opinion == AiPlayDecision.WillPlay) {
            turnedDown.remove(spell.getHostCard().getId());
        } else if (opinion != AiPlayDecision.CantAfford && opinion != AiPlayDecision.CantAffordX && !spell.isCastFaceDown()) {
            turnedDown.add(spell.getHostCard().getId());
        }
    }

    /**
     * Whether this play, approved for a main phase, should wait for others that use more mana. all: everything the AI could
     * play now; turnedDown: the cards it would rather keep, see {@link #remember}.
     */
    static boolean mustWait(final Player ai, final SpellAbility sa, final List<SpellAbility> all, final Set<Integer> turnedDown) {
        // the land it is to wake up is set aside for that by now, but what is in hand may be paid for with it
        final Card land = wakesALand(sa) && sa.usesTargeting() ? sa.getTargetCard() : null;
        final boolean held = land != null && AiCardMemory.isRememberedCard(ai, land, AiCardMemory.MemorySet.HELD_MANA_SOURCES_FOR_MAIN2);
        if (held) {
            AiCardMemory.forgetCard(ai, land, AiCardMemory.MemorySet.HELD_MANA_SOURCES_FOR_MAIN2);
        }
        final boolean waits = isWorthWaitingFor(ai, sa, all, turnedDown);
        if (held && !waits) {
            AiCardMemory.rememberCard(ai, land, AiCardMemory.MemorySet.HELD_MANA_SOURCES_FOR_MAIN2);
        }
        return waits;
    }

    private static boolean isWorthWaitingFor(final Player ai, final SpellAbility sa, final List<SpellAbility> all, final Set<Integer> turnedDown) {
        final PhaseHandler ph = ai.getGame().getPhaseHandler();
        final PhaseType now = ph.getPhase();
        if (!ph.isPlayerTurn(ai) || !ai.getGame().getStack().isEmpty() || sa.isPwAbility() || LastCards.landPaysForItself(ai, sa)) {
            return false;
        }
        if (now.isBefore(PhaseType.MAIN1)) {
            return price(ai, sa) > 0 && !belongsBeforeTheDraw(sa);
        }
        if (AttackDiscount.needsTheManaOf(ai, sa, price(ai, sa))) {
            return true;
        }
        if (now == PhaseType.COMBAT_BEGIN || now == PhaseType.COMBAT_DECLARE_ATTACKERS || now == PhaseType.COMBAT_DAMAGE || now == PhaseType.COMBAT_END) {
            if (!sa.isActivatedAbility()) {
                return false;
            }
        } else if (!now.isMain() && !(now == PhaseType.COMBAT_DECLARE_BLOCKERS && (onlyAddsPower(sa) || sa.isActivatedAbility() && !isInAFight(ai)))) {
            return false;
        }
        if (onlyAddsPower(sa) && now.isMain()) {
            return true; // once blockers are declared, or not at all
        }
        final int least = isMinor(sa) || isSmallBounce(ai, sa) || isSmallKill(ai, sa) ? MINOR : now == PhaseType.MAIN2 ? Math.min(1, leastGain(ai, sa)) : leastGain(ai, sa);
        final int price = least == -1 ? 0 : price(ai, sa);
        if (price <= 0) {
            return false;
        }
        final List<SpellAbility> waiting = new ArrayList<>();
        for (final SpellAbility other : now.isMain() ? all : fromHand(ai)) {
            if (isPermanentInHand(ai, other) && !turnedDown.contains(other.getHostCard().getId()) && !other.getHostCard().equals(sa.getHostCard())
                    && waiting.stream().noneMatch(w -> w.getHostCard().equals(other.getHostCard()))) {
                other.setActivatingPlayer(ai);
                waiting.add(other);
            }
        }
        final int mana = Math.max(price, ComputerUtilMana.getAvailableManaEstimate(ai, true));
        final int worth = worthInMana(ai, sa, price);
        if (waiting.isEmpty() || !gains(ai, waiting, price, worth, mana, least)) {
            return false;
        }
        final List<SpellAbility> wanted = new ArrayList<>(waiting);
        waiting.removeIf(w -> now.isMain() && !ComputerUtilAbility.checkRestrictions(w, ai) || !ComputerUtilCost.canPayCost(w, ai, false));
        if (waiting.isEmpty() || !gains(ai, waiting, price, worth, mana, least)) {
            note(ai, sa, "other colours: " + wanted);
            return false;
        }
        if (almostWon(ai) || ComputerUtil.aiLifeInDanger(ai, true, 0)) {
            note(ai, sa, "this fight matters more");
            return false;
        }
        return true;
    }

    /**
     * A counterspell in hand is a play for the opponent's turn: this play is left out when the turn uses its mana at least as
     * well with the counterspell's share kept back. With five lands, a creature for three, one for five and Counterspell it is
     * the one for three; with four lands and a creature for four the creature comes down. The AI counters whatever it has the
     * mana for, but it used to tap out every turn, and half the counterspells it drew never had a chance. Only plays for three
     * or less wait: with the best creature in hand held back for a counterspell too, more spells were countered and no more
     * games won (1,152 games of the decks with counterspells: -0.3 points [-2.0, +1.4]).
     */
    static boolean keepsUpACounterspell(final Player ai, final SpellAbility sa, final List<SpellAbility> all, final Set<Integer> turnedDown) {
        final PhaseHandler ph = ai.getGame().getPhaseHandler();
        final Card host = sa.getHostCard();
        if (!ph.isPlayerTurn(ai) || !ph.getPhase().isMain() || !ai.getGame().getStack().isEmpty() || host == null || sa.isPwAbility() || LastCards.landPaysForItself(ai, sa)) {
            return false;
        }
        final boolean commander = sa.isSpell() && host.isCommander();
        final int price = price(ai, sa);
        if (price <= 0 || price > 3 || commander || leastGain(ai, sa) == -1) {
            return false;
        }
        final int mana = Math.max(price, ComputerUtilMana.getAvailableManaEstimate(ai, true));
        int counter = 0;
        boolean narrow = false;
        for (final SpellAbility other : all) {
            if (other.isSpell() && other.getApi() == ApiType.Counter && other.usesTargeting() && !other.costHasManaX() && other.getHostCard() != null
                    && !other.getHostCard().equals(host) && other.getHostCard().isInZone(ZoneType.Hand)) {
                other.setActivatingPlayer(ai);
                final int its = price(ai, other);
                if (its > 0 && its <= mana && (counter == 0 || its < counter) && ComputerUtilCost.canPayCost(other, ai, false)) {
                    counter = its;
                    narrow = !isBroad(other);
                }
            }
        }
        if (counter == 0 || mana - price >= counter) {
            return false;
        }
        final List<SpellAbility> others = new ArrayList<>();
        for (final SpellAbility other : all) {
            if (isPermanentInHand(ai, other) && !turnedDown.contains(other.getHostCard().getId()) && !other.getHostCard().equals(host)
                    && others.stream().noneMatch(w -> w.getHostCard().equals(other.getHostCard()))) {
                other.setActivatingPlayer(ai);
                if (ComputerUtilCost.canPayCost(other, ai, false)) {
                    others.add(other);
                }
            }
        }
        final int beside = mostMana(ai, others, mana - counter);
        final int now = price + mostMana(ai, others, mana - price) + (narrow ? 1 : 0);
        if (beside + counter < now || beside + counter == now && beside == 0) {
            return false;
        }
        int theirHand = 0;
        int theirPower = 0;
        for (final Player opponent : ai.getOpponents()) {
            theirHand += opponent.getCardsIn(ZoneType.Hand).size() + opponent.getCardsIn(ZoneType.Command).size();
            theirPower += opponent.getCreaturesInPlay().stream().mapToInt(LooseEnds::power).sum();
        }
        final int power = ai.getCreaturesInPlay().stream().mapToInt(LooseEnds::power).sum();
        return theirHand > 0 && theirPower < power + 4 && !almostWon(ai) && !ComputerUtil.aiLifeInDanger(ai, true, 0);
    }

    /** Counters any spell, or any creature or noncreature spell. */
    private static boolean isBroad(final SpellAbility counter) {
        final String what = counter.getParamOrDefault("ValidTgts", "Card");
        return "Card".equals(what) || what.startsWith("Creature") || what.startsWith("Card.nonCreature");
    }

    private static void note(final Player ai, final SpellAbility sa, final String why) {
        if (AiController.DEBUG_CAST_AI) {
            System.out.println("CastAiDebug: T" + ai.getGame().getPhaseHandler().getTurn() + " " + ai.getGame().getPhaseHandler().getPhase() + " "
                    + ai.getName() + " does not wait with " + sa.getHostCard().getName() + ": " + why);
        }
    }

    /** What is in hand or in the command zone. Not what may be cast now: in combat nothing may, so nothing was waited for. */
    private static List<SpellAbility> fromHand(final Player ai) {
        final List<SpellAbility> spells = new ArrayList<>();
        for (final Card host : ai.getCardsIn(List.of(ZoneType.Hand, ZoneType.Command))) {
            for (final SpellAbility sa : host.getSpellAbilities()) {
                sa.setActivatingPlayer(ai);
                spells.add(sa);
            }
        }
        return spells;
    }

    private static boolean isInAFight(final Player ai) {
        final Combat combat = ai.getGame().getCombat();
        return combat != null && ai.getCreaturesInPlay().anyMatch(combat::isBlocked);
    }

    /**
     * What an ability of a permanent does, in the mana that a card with that effect costs: it is there next turn too, and five
     * mana for one counter or for a 1/1 token are not the better use of a turn than a creature for three.
     */
    private static int worthInMana(final Player ai, final SpellAbility sa, final int price) {
        if (!sa.isActivatedAbility() || sa.getSubAbility() != null || sa.getApi() == null) {
            return price;
        }
        final Card host = sa.getHostCard();
        final int worth;
        switch (sa.getApi()) {
        case PutCounterAll:
            worth = CardLists.getValidCards(ai.getCreaturesInPlay(), sa.getParamOrDefault("ValidCards", "Creature"), ai, host, sa).size();
            break;
        case PutCounter:
            if (!"P1P1".equals(sa.getParam("CounterType"))) {
                return price;
            }
            worth = AbilityUtils.calculateAmount(host, sa.getParamOrDefault("CounterNum", "1"), sa);
            break;
        case Draw:
            worth = 2 * AbilityUtils.calculateAmount(host, sa.getParamOrDefault("NumCards", "1"), sa);
            break;
        case Token:
            final Matcher size = TOKEN_SIZE.matcher(sa.getParamOrDefault("TokenScript", ""));
            if (!size.find()) {
                return price;
            }
            worth = Math.max(1, Integer.parseInt(size.group(1))) * AbilityUtils.calculateAmount(host, sa.getParamOrDefault("TokenAmount", "1"), sa);
            break;
        default:
            return price;
        }
        return Math.max(1, Math.min(price, worth));
    }

    private static boolean gains(final Player ai, final List<SpellAbility> waiting, final int price, final int worth, final int mana, final int least) {
        final int without = mostMana(ai, waiting, mana);
        if (least == MINOR) {
            return without > mostMana(ai, waiting, mana - price);
        }
        // one more mana is no reason to keep a dragon in hand for two small creatures
        final boolean dearest = least == 1 && waiting.stream().noneMatch(w -> price(ai, w) > price);
        return without > 0 && without - worth - mostMana(ai, waiting, mana - price) >= (dearest ? 2 : least);
    }

    /** The most of this mana that a choice of these spells can use. */
    static int mostMana(final Player ai, final List<SpellAbility> spells, final int mana) {
        final boolean[] sums = new boolean[Math.max(0, mana) + 1];
        sums[0] = true;
        for (final SpellAbility spell : spells) {
            final int price = price(ai, spell);
            for (int i = sums.length - 1; price > 0 && i >= price; i--) {
                sums[i] |= sums[i - price];
            }
        }
        int most = sums.length - 1;
        while (!sums[most]) {
            most--;
        }
        return most;
    }

    static int price(final Player ai, final SpellAbility sa) {
        final Cost cost = sa.getPayCosts();
        if (cost == null) {
            return 0;
        }
        final int land = wakesALand(sa) ? 1 : 0;
        if (cost.getTotalMana() == null || cost.hasNoManaCost()) {
            return land == 0 ? 0 : land + tapsForMana(sa);
        }
        return ComputerUtilMana.calculateManaCost(cost, sa, ai, true, 0, false).getConvertedManaCost() + land + tapsForMana(sa);
    }

    /** A land, or a creature that taps for mana, makes none this turn when it taps for its other ability. */
    private static int tapsForMana(final SpellAbility sa) {
        return sa.isActivatedAbility() && sa.getPayCosts().hasTapCost() && !sa.getHostCard().getManaAbilities().isEmpty() && !sa.getHostCard().isTapped() ? 1 : 0;
    }

    /**
     * Makes a creature of one of the AI's untapped lands, which then attacks, and there is one mana less after combat. With
     * Llanowar Loamspeaker and three Forests the AI attacked with a 3/3 Forest turn after turn, two mana each time, and
     * Tireless Tracker and Questing Beast stayed in its hand.
     */
    private static boolean wakesALand(final SpellAbility sa) {
        if (!sa.isActivatedAbility() || sa.getApi() != ApiType.Animate || sa.getPayCosts().hasTapCost() && sa.getHostCard().isLand()) {
            return false;
        }
        if (sa.usesTargeting() && sa.getTargetCard() == null) {
            return sa.getParamOrDefault("ValidTgts", "").startsWith("Land"); // the target is chosen later
        }
        final Card land = sa.usesTargeting() ? sa.getTargetCard() : sa.getHostCard();
        return land != null && land.isLand() && !land.isTapped() && !land.getManaAbilities().isEmpty() && !land.hasKeyword(Keyword.VIGILANCE)
                && !sa.getParamOrDefault("Keywords", "").contains("Vigilance");
    }

    /** A permanent, or a sorcery that makes one or brings one back: Zombify for Gray Merchant waited behind Rogue's Passage. */
    static boolean isPermanentInHand(final Player ai, final SpellAbility sa) {
        final Card host = sa.getHostCard();
        if (!sa.isSpell() || host == null || !host.isInZone(ZoneType.Hand) && !host.isInZone(ZoneType.Command) || sa.isCastFaceDown() || sa.costHasManaX()) {
            return false;
        }
        if (host.isPermanent()) {
            return !host.isLand() && !host.isAura() && !host.hasKeyword(Keyword.FLASH);
        }
        if (!host.isSorcery()) {
            return false;
        }
        if (sa.getApi() == ApiType.Token) {
            return !sa.usesTargeting() && !sa.hasParam("AILogic");
        }
        if (sa.getApi() != ApiType.ChangeZone || !"Graveyard".equals(sa.getParam("Origin")) || !"Battlefield".equals(sa.getParam("Destination")) || !sa.usesTargeting()) {
            return false;
        }
        sa.setActivatingPlayer(ai);
        return CardLists.getTargetableCards(ai.getGame().getCardsIn(ZoneType.Graveyard), sa).anyMatch(c -> c.getCMC() >= price(ai, sa));
    }

    /**
     * How much more mana the turn has to use without this play to let it wait: -1 when it never waits, 0 for an ability of
     * something in play (a card from the hand is worth more than a level or an Equipment moved), 1 for a spell that is as
     * good after combat, 2 for what helps in combat.
     */
    private static int leastGain(final Player ai, final SpellAbility sa) {
        final Card host = sa.getHostCard();
        if (host == null || sa.isManaAbility() || sa.isSpell() && !host.getManaAbilities().isEmpty()) {
            return -1;
        }
        if (sa.isSpell() && host.isEquipment() && ai.getCreaturesInPlay().isEmpty()) {
            return 0; // a creature to wear it comes first
        }
        boolean combat = sa.isSpell() && host.isPermanent();
        for (SpellAbility part = sa; part != null; part = part.getSubAbility()) {
            final ApiType api = part.getApi();
            if (api == null) {
                continue;
            }
            switch (api) {
            case Mana:
            case AddTurn:
            case AddPhase:
            case DestroyAll:
            case DamageAll:
            case ChangeZoneAll:
            case SacrificeAll:
                return -1;
            case Token:
                if (part.getParamOrDefault("TokenScript", "").contains("treasure")) {
                    return -1;
                }
                break;
            case ChangeZone:
                if ("Battlefield".equals(part.getParam("Destination")) && "Library".equals(part.getParam("Origin"))) {
                    return sa.isActivatedAbility() && host.isLand() && price(ai, sa) > 3 ? 0 : -1; // lands or something for free, but not Urza's Cave for The One Ring
                }
                combat |= "Battlefield".equals(part.getParam("Origin"));
                break;
            case Attach:
                combat |= host.isEquipment() && !host.isEquipping(); // Boots for the commander before a mana rock
                break;
            case ClassLevelUp:
                break;
            case Animate:
                if (wakesALand(sa)) {
                    return 1; // three damage are not worth a turn without a play
                }
                combat = true;
                break;
            case Pump:
            case PumpAll:
            case AnimateAll:
            case Destroy:
            case DealDamage:
            case Fight:
            case GainControl:
            case Tap:
            case TapAll:
            case Effect:
            case PutCounter:
            case PutCounterAll:
                combat = true;
                break;
            default:
                break;
            }
        }
        final boolean ability = sa.isActivatedAbility();
        return combat || host.isAura() ? 2 : ability ? 0 : 1;
    }

    /** Something for the upkeep: the script says so, or the card that is put on top of the library is drawn next. */
    private static boolean belongsBeforeTheDraw(final SpellAbility sa) {
        for (SpellAbility part = sa; part != null; part = part.getSubAbility()) {
            if (part.hasParam("ActivationPhases") || "Library".equals(part.getParam("Destination")) || part.getParamOrDefault("AILogic", "").contains("Upkeep")) {
                return true;
            }
        }
        return false;
    }

    /** Lathliss: +1/+0 for all Dragons, at instant speed. */
    private static boolean onlyAddsPower(final SpellAbility sa) {
        return sa.isActivatedAbility() && sa.getApi() == ApiType.PumpAll && sa.getSubAbility() == null && sa.hasParam("NumAtt") && !sa.isCurse()
                && !sa.hasParam("KW") && "0".equals(sa.getParamOrDefault("NumDef", "0").replace("+", "")) && !"True".equals(sa.getParam("SorcerySpeed"));
    }

    /** A creature tapped, some life, a little more power: all of it only for this turn. */
    private static boolean isMinor(final SpellAbility sa) {
        if (!sa.isActivatedAbility()) {
            return false;
        }
        for (SpellAbility part = sa; part != null; part = part.getSubAbility()) {
            final ApiType api = part.getApi();
            if (api == ApiType.Effect && !part.hasParam("Duration")) {
                continue;
            }
            if (api != ApiType.Tap && api != ApiType.GainLife && api != ApiType.Pump && api != ApiType.PumpAll && api != ApiType.ChooseColor
                    && api != ApiType.Scry && api != ApiType.Surveil && api != ApiType.Debuff && api != ApiType.Cleanup || "Permanent".equals(part.getParam("Duration"))) {
                return false;
            }
        }
        return true;
    }

    /**
     * Cyclonic Rift on a creature for two or three: they cast it again, and what could have been cast here instead is a turn
     * late. In 3,456 games 79 of 173 such spells before combat left a permanent in hand that had been payable.
     */
    private static boolean isSmallBounce(final Player ai, final SpellAbility sa) {
        if (!sa.isSpell() || sa.getApi() != ApiType.ChangeZone || sa.getHostCard().isPermanent() || !"Battlefield".equals(sa.getParam("Origin"))
                || !"Hand".equals(sa.getParam("Destination"))) {
            return false;
        }
        final Card target = sa.getTargetCard();
        return target != null && target.getController().isOpponentOf(ai) && !target.isLand() && !target.isPlaneswalker()
                && target.getCMC() <= price(ai, sa) + 1 && !BounceValue.losesSomething(ai, target);
    }

    /** Void Rend on a mana rock while the commander could be cast: the rock will still be there next turn. */
    private static boolean isSmallKill(final Player ai, final SpellAbility sa) {
        if (!sa.isSpell() || sa.getHostCard().isPermanent() || sa.getApi() != ApiType.Destroy
                && !(sa.getApi() == ApiType.ChangeZone && "Battlefield".equals(sa.getParam("Origin")) && "Exile".equals(sa.getParam("Destination")))) {
            return false;
        }
        final Card target = sa.getTargetCard();
        return target != null && target.getController().isOpponentOf(ai) && !target.isLand() && !target.isPlaneswalker() && !target.isToken()
                && target.getCMC() <= 2 && target.getCMC() < price(ai, sa) && target.getAttachedTo() == null && target.getAttachedCards().isEmpty()
                && (!target.isCreature() || target.getNetPower() <= 1);
    }

    /** The creatures that can attack are close to ending the game: then everything for the attack. */
    private static boolean almostWon(final Player ai) {
        int power = 4;
        for (final Card c : ai.getCreaturesInPlay()) {
            if (!c.isTapped() && !c.isSick()) {
                power += Math.max(0, c.getNetCombatDamage());
            }
        }
        for (final Player opponent : ai.getOpponents()) {
            if (power >= opponent.getLife()) {
                return true;
            }
        }
        return false;
    }
}
