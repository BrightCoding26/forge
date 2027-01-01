package forge.ai;

import forge.game.card.CardLists;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import forge.game.ability.ApiType;
import forge.game.card.Card;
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
        final PhaseHandler ph = ai.getGame().getPhaseHandler();
        final PhaseType now = ph.getPhase();
        if (!ph.isPlayerTurn(ai) || !ai.getGame().getStack().isEmpty() || sa.isPwAbility()) {
            return false;
        }
        if (now.isBefore(PhaseType.MAIN1)) {
            return price(ai, sa) > 0 && !belongsBeforeTheDraw(sa);
        }
        if (now == PhaseType.COMBAT_BEGIN || now == PhaseType.COMBAT_DECLARE_ATTACKERS) {
            if (!sa.isActivatedAbility()) {
                return false;
            }
        } else if (!now.isMain() && !(now == PhaseType.COMBAT_DECLARE_BLOCKERS && onlyAddsPower(sa))) {
            return false;
        }
        if (onlyAddsPower(sa) && now.isMain()) {
            return true; // once blockers are declared, or not at all
        }
        final int least = isMinor(sa) ? MINOR : now == PhaseType.MAIN2 ? Math.min(1, leastGain(sa)) : leastGain(sa);
        final int price = least == -1 ? 0 : price(ai, sa);
        if (price <= 0) {
            return false;
        }
        final List<SpellAbility> waiting = new ArrayList<>();
        for (final SpellAbility other : all) {
            if (isPermanentInHand(ai, other) && !turnedDown.contains(other.getHostCard().getId()) && !other.getHostCard().equals(sa.getHostCard())
                    && waiting.stream().noneMatch(w -> w.getHostCard().equals(other.getHostCard()))) {
                other.setActivatingPlayer(ai);
                waiting.add(other);
            }
        }
        final int mana = Math.max(price, ComputerUtilMana.getAvailableManaEstimate(ai, true));
        if (waiting.isEmpty() || !gains(ai, waiting, price, mana, least)) {
            return false;
        }
        final List<SpellAbility> wanted = new ArrayList<>(waiting);
        waiting.removeIf(w -> now.isMain() && !ComputerUtilAbility.checkRestrictions(w, ai) || !ComputerUtilCost.canPayCost(w, ai, false));
        if (waiting.isEmpty() || !gains(ai, waiting, price, mana, least)) {
            note(ai, sa, "other colours: " + wanted);
            return false;
        }
        if (almostWon(ai) || ComputerUtil.aiLifeInDanger(ai, true, 0)) {
            note(ai, sa, "this fight matters more");
            return false;
        }
        return true;
    }

    private static void note(final Player ai, final SpellAbility sa, final String why) {
        if (AiController.DEBUG_CAST_AI) {
            System.out.println("CastAiDebug: T" + ai.getGame().getPhaseHandler().getTurn() + " " + ai.getGame().getPhaseHandler().getPhase() + " "
                    + ai.getName() + " does not wait with " + sa.getHostCard().getName() + ": " + why);
        }
    }

    private static boolean gains(final Player ai, final List<SpellAbility> waiting, final int price, final int mana, final int least) {
        final int without = mostMana(ai, waiting, mana);
        if (least == MINOR) {
            return without > mostMana(ai, waiting, mana - price);
        }
        // one more mana is no reason to keep a dragon in hand for two small creatures
        final boolean dearest = least == 1 && waiting.stream().noneMatch(w -> price(ai, w) > price);
        return without > 0 && without - price - mostMana(ai, waiting, mana - price) >= (dearest ? 2 : least);
    }

    /** The most of this mana that a choice of these spells can use. */
    private static int mostMana(final Player ai, final List<SpellAbility> spells, final int mana) {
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

    private static int price(final Player ai, final SpellAbility sa) {
        final Cost cost = sa.getPayCosts();
        if (cost == null || cost.getTotalMana() == null || cost.hasNoManaCost()) {
            return 0;
        }
        // a land that taps for its ability makes no mana this turn
        return ComputerUtilMana.calculateManaCost(cost, sa, ai, true, 0, false).getConvertedManaCost()
                + (sa.isActivatedAbility() && cost.hasTapCost() && sa.getHostCard().isLand() && !sa.getHostCard().isTapped() ? 1 : 0);
    }

    /** A permanent, or a sorcery that makes one or brings one back: Zombify for Gray Merchant waited behind Rogue's Passage. */
    private static boolean isPermanentInHand(final Player ai, final SpellAbility sa) {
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
    private static int leastGain(final SpellAbility sa) {
        final Card host = sa.getHostCard();
        if (host == null || host.isCommander() && sa.isSpell() || sa.isManaAbility() || sa.isSpell() && !host.getManaAbilities().isEmpty()) {
            return -1;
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
                    return -1; // lands or something for free
                }
                combat |= "Battlefield".equals(part.getParam("Origin"));
                break;
            case Attach:
            case ClassLevelUp:
                break;
            case Pump:
            case PumpAll:
            case Animate:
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
