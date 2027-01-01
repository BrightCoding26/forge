package forge.ai;

import forge.ai.ability.TokenAi;
import forge.game.ability.AbilityUtils;
import forge.game.ability.ApiType;
import forge.game.card.Card;
import forge.game.card.CardCollection;
import forge.game.card.CardLists;
import forge.game.card.CounterEnumType;
import forge.game.keyword.Keyword;
import forge.game.player.Player;
import forge.game.spellability.AbilitySub;
import forge.game.spellability.SpellAbility;
import forge.game.zone.ZoneType;

import java.util.ArrayList;
import java.util.List;

/**
 * "Choose one": what each of the choices is worth at this moment.
 *
 * The AI shuffled the choices and took the first it was willing to play, so a Charm that could destroy the opponent's best
 * creature was as often used to draw a card. All the numbers are in the units of {@link Trade#value}: a card is about 60, a
 * middling creature 180.
 */
public final class Modes {
    private static final int CARD = 60;

    private Modes() {
    }

    /** What this mode gains, as it is aimed now. */
    public static int worth(final Player ai, final AbilitySub mode) {
        return worth(ai, (SpellAbility) mode);
    }

    /**
     * Of the loyalty abilities of a planeswalker the AI used the first it was willing to, the most costly in front: three
     * loyalty to destroy a token, when it could have drawn a card and grown. The one worth most, where that can be told.
     *
     * @param accepts whether the AI would use this ability now; aims it as well
     */
    static SpellAbility bestLoyaltyAbility(final Player ai, final SpellAbility chosen, final Iterable<SpellAbility> all, final java.util.function.Predicate<SpellAbility> accepts) {
        if (!chosen.isPwAbility() || chosen.hasParam("Ultimate") || !known(chosen)) {
            return chosen;
        }
        SpellAbility best = chosen;
        int most = loyaltyWorth(ai, chosen);
        final StringBuilder line = new StringBuilder(" | " + most + " " + chosen.getApi() + " " + chosen.getTargets());
        for (final SpellAbility other : all) {
            if (other == chosen || !other.isPwAbility() || other.getHostCard() != chosen.getHostCard() || !known(other)) {
                continue;
            }
            other.setActivatingPlayer(ai);
            if (!accepts.test(other)) {
                continue;
            }
            final int w = loyaltyWorth(ai, other);
            line.append(" | " + w + " " + other.getApi() + " " + other.getTargets());
            if (w > most) {
                most = w;
                best = other;
            }
        }
        if (AiController.DEBUG_CAST_AI && line.indexOf(" | ") != line.lastIndexOf(" | ")) {
            System.out.println("CastAiDebug: loyalty of " + chosen.getHostCard().getName() + " " + chosen.getHostCard().getCurrentLoyalty() + ":" + line + " -> " + best.getApi());
        }
        return best;
    }

    /** "You may sacrifice an artifact. If you do, draw a card": the AI always did, with its best artifact when it had no other. */
    static boolean asksTooMuch(final Player ai, final SpellAbility sa, final forge.game.cost.Cost cost) {
        final forge.game.cost.CostSacrifice give = cost.getCostPartByType(forge.game.cost.CostSacrifice.class);
        if (give == null || give.payCostFromSource() || !known(sa)) {
            return false;
        }
        final CardCollection own = LooseEnds.byValue(CardLists.filter(CardLists.getValidCards(ai.getCardsIn(ZoneType.Battlefield), give.getType().split(";"),
                ai, sa.getHostCard(), sa), c -> c.canBeSacrificedBy(sa, true)));
        int price = 0;
        int n = give.getAbilityAmount(sa);
        for (int i = own.size() - 1; i >= 0 && n > 0; i--, n--) {
            price += own.get(i).isLand() ? 90 : Trade.value(own.get(i));
        }
        final int gain = worth(ai, sa);
        if (AiController.DEBUG_CAST_AI) {
            System.out.println("CastAiDebug: " + sa.getHostCard().getName() + " asks for a sacrifice worth " + price + " and gives " + gain + (price > gain + 20 ? ": no" : ": yes"));
        }
        return price > gain + 20;
    }

    /** A creature is worth a card to keep. */
    public static boolean worthSaving(final Player ai, final Card c) {
        return c.getController().equals(ai) && (c.isCommander() || Trade.value(c) >= 130);
    }

    private static int loyaltyWorth(final Player ai, final SpellAbility sa) {
        final Card walker = sa.getHostCard();
        final forge.game.cost.CostPart cost = sa.getPayCosts().getCostParts().get(0);
        final int n = cost.convertAmount() == null ? 1 : cost.convertAmount();
        final int change = cost instanceof forge.game.cost.CostRemoveCounter ? -n : cost instanceof forge.game.cost.CostPutCounter ? n : 0;
        // the first points of loyalty keep it alive, and its next turns are worth a card each
        final int left = walker.getCurrentLoyalty() + change;
        return worth(ai, sa) + 12 * change - (left <= 0 ? 100 : left == 1 ? 15 : 0);
    }

    /** Whether the numbers below mean something for all that the ability does. */
    private static boolean known(final SpellAbility sa) {
        for (SpellAbility part = sa; part != null; part = part.getSubAbility()) {
            switch (part.getApi() == null ? ApiType.Effect : part.getApi()) {
            case Destroy: case GainControl: case Fight: case ChangeZone: case DestroyAll: case ChangeZoneAll: case DamageAll: case DealDamage:
            case Draw: case Discard: case Sacrifice: case Token: case PutCounter: case GainLife: case LoseLife: case Dig: case Scry:
            case Surveil: case Mill: case Cleanup: case Seek: case MakeCard:
                break;
            default:
                return false;
            }
        }
        return true;
    }

    private static int worth(final Player ai, final SpellAbility mode) {
        int sum = 0;
        for (SpellAbility part = mode; part != null; part = part.getSubAbility()) {
            // "if you do" is not true before it is paid for
            if (part.getApi() != null && (part.metConditions() || part.getParamOrDefault("ConditionDefined", "").matches("Sacrificed|Discarded|Exiled|Returned|Tapped"))) {
                sum += worth(ai, part, part == mode);
            }
        }
        final String cost = mode.getParam("ModeCost");
        return cost == null ? sum : sum - 12 * new forge.game.cost.Cost(cost, false).getTotalMana().getCMC();
    }

    private static int worth(final Player ai, final SpellAbility part, final boolean first) {
        final int gain = first ? 45 : 15;
        switch (part.getApi()) {
        case Destroy:
            return taken(ai, part, c -> c.hasKeyword(Keyword.INDESTRUCTIBLE) ? 0 : value(c));
        case GainControl:
            return taken(ai, part, c -> Trade.value(c) * 3 / 2);
        case Fight:
            return taken(ai, part, c -> c.getController().isOpponentOf(ai) ? Trade.value(c) * 4 / 5 : 0);
        case ChangeZone:
            return moved(ai, part);
        case DestroyAll:
        case ChangeZoneAll:
            return Tutors.sweeps(ai, part);
        case DamageAll:
            return Tutors.sweeps(ai, part) + (part.hasParam("ValidPlayers") ? 10 : 0);
        case DealDamage:
            return damage(ai, part);
        case Counter: {
            final SpellAbility spell = part.getTargets().getFirstTargetedSpell();
            return spell == null ? gain : 90 + 40 * spell.getHostCard().getCMC();
        }
        case Draw: {
            final int n = amount(part, "NumCards", "1");
            int sum = 0;
            for (final Player p : players(part)) {
                final int room = Math.max(0, p.getMaxHandSize() + 1 - p.getCardsIn(ZoneType.Hand).size());
                sum += p.isOpponentOf(ai) ? -CARD * n : CARD * Math.min(n, room) + 10 * Math.max(0, n - room);
            }
            return sum;
        }
        case Discard: {
            final String how = part.getParamOrDefault("Mode", "TgtChoose");
            int sum = 0;
            for (final Player p : players(part)) {
                final int hand = p.getCardsIn(ZoneType.Hand).size();
                final int n = "Hand".equals(how) ? hand : Math.min(hand, amount(part, "NumCards", "1"));
                sum += p.isOpponentOf(ai) ? n * (how.contains("YouChoose") ? 85 : hand <= n ? 65 : 45) : -35 * n;
            }
            return sum;
        }
        case Sacrifice: {
            int sum = 0;
            for (final Player p : part.hasParam("SacValid") ? players(part) : new ArrayList<Player>()) {
                final CardCollection own = LooseEnds.byValue(CardLists.getValidCards(p.getCardsIn(ZoneType.Battlefield), part.getParam("SacValid"),
                        ai, part.getHostCard(), part));
                int n = amount(part, "Amount", "1");
                for (int i = own.size() - 1; i >= 0 && n > 0; i--, n--) { // the least of them
                    sum += p.isOpponentOf(ai) ? value(own.get(i)) : -value(own.get(i));
                }
            }
            return sum;
        }
        case Token: {
            final Card token = part.hasParam("TokenScript") ? TokenAi.spawnToken(ai, part) : null;
            if (token == null) {
                return gain;
            }
            final int n = amount(part, "TokenAmount", "1") * part.getParam("TokenScript").split(",").length;
            return n * (token.isCreature() && token.getNetToughness() < 1 ? 0 : Trade.value(token)) * (part.getParamOrDefault("TokenOwner", "You").matches(".*(Opponent|Targeted).*") ? -1 : 1);
        }
        case PutCounter: {
            final int n = amount(part, "CounterNum", "1");
            if (!"P1P1".equals(part.getParam("CounterType"))) {
                return gain;
            }
            return 32 * n * Math.max(1, part.isDividedAsYouChoose() ? 1 : cards(part).size());
        }
        case PutCounterAll:
            return "P1P1".equals(part.getParam("CounterType")) && part.hasParam("ValidCards") ? 28 * amount(part, "CounterNum", "1")
                    * CardLists.getValidCards(ai.getCardsIn(ZoneType.Battlefield), part.getParam("ValidCards"), ai, part.getHostCard(), part).size() : gain;
        case Pump:
            return pumped(ai, part, gain);
        case PumpAll:
            return 20 + 15 * Math.min(6, part.hasParam("ValidCards") ? CardLists.getValidCards(ai.getGame().getCardsIn(ZoneType.Battlefield),
                    part.getParam("ValidCards"), ai, part.getHostCard(), part).size() : 2);
        case TapAll:
            return 20 * (part.hasParam("ValidCards") ? CardLists.getValidCards(ai.getGame().getCardsIn(ZoneType.Battlefield),
                    part.getParam("ValidCards"), ai, part.getHostCard(), part).size() : 2);
        case GainLife: {
            final int n = amount(part, "LifeAmount", "1");
            int sum = 0;
            for (final Player p : players(part)) {
                sum += p.isOpponentOf(ai) ? -6 * n : n * (p.getLife() <= 8 ? 14 : 6);
            }
            return sum;
        }
        case LoseLife: {
            final int n = amount(part, "LifeAmount", "1");
            int sum = 0;
            for (final Player p : players(part)) {
                sum += hurt(ai, p, n);
            }
            return sum;
        }
        case CopyPermanent: {
            int best = 0;
            for (final Card c : cards(part)) {
                best = Math.max(best, Trade.value(c));
            }
            return best == 0 ? 100 : best;
        }
        case CopySpellAbility:
            return 80;
        case Dig:
        case Seek:
        case MakeCard:
            return CARD;
        case Scry:
        case Surveil:
        case Mill:
            return 15;
        case Cleanup:
        case TargetOnly:
            return 0;
        default:
            return gain;
        }
    }

    /** What its loss costs a player; a Mind Stone is not much once there are lands enough. */
    private static int value(final Card c) {
        if (c.isCreature() || c.isLand() || c.isToken() || c.getManaAbilities().isEmpty() || c.getCMC() > 3) {
            return Trade.value(c);
        }
        return CardLists.count(c.getController().getCardsIn(ZoneType.Battlefield), Card::isLand) <= 4 ? 150 : 90;
    }

    private interface Worth {
        int of(Card c);
    }

    /** Theirs counts for the AI, its own against it. */
    private static int taken(final Player ai, final SpellAbility part, final Worth worth) {
        int sum = 0;
        for (final Card c : cards(part)) {
            final int w = c.isLand() && !c.isCreature() ? 90 : worth.of(c);
            sum += c.getController().isOpponentOf(ai) ? w : -w;
        }
        return sum;
    }

    private static int moved(final Player ai, final SpellAbility part) {
        final String from = part.getParamOrDefault("Origin", "");
        final String to = part.getParamOrDefault("Destination", "");
        if (from.contains("Library")) {
            return ("Battlefield".equals(to) ? 80 : "Hand".equals(to) ? 75 : 55) * Math.max(1, amount(part, "ChangeNum", "1"));
        }
        if (from.contains("Hand")) {
            return "Battlefield".equals(to) ? 90 : 10;
        }
        int sum = 0;
        for (final Card c : cards(part)) {
            final boolean theirs = c.getController().isOpponentOf(ai);
            if (from.contains("Graveyard")) {
                sum += "Battlefield".equals(to) ? c.isCreature() ? Trade.value(c) : 70 + 40 * c.getCMC()
                        : "Hand".equals(to) ? 55 + 5 * c.getCMC() : theirs ? 12 : 0;
            } else if ("Hand".equals(to)) {
                sum += !theirs ? CARD : c.isToken() ? Trade.value(c) : 25 + value(c) / 3;
            } else if ("Exile".equals(to) && comesBack(part)) {
                sum += theirs ? c.isToken() ? Trade.value(c) : 20 : 75; // the AI blinks its own to save it, or for what it does
            } else {
                sum += theirs ? value(c) + 10 : -value(c);
            }
        }
        return sum;
    }

    private static boolean comesBack(final SpellAbility part) {
        for (SpellAbility sub = part.getSubAbility(); sub != null; sub = sub.getSubAbility()) {
            if (sub.getApi() == ApiType.DelayedTrigger || sub.getApi() == ApiType.ChangeZone && "Exile".equals(sub.getParam("Origin"))) {
                return true;
            }
        }
        return false;
    }

    private static int damage(final Player ai, final SpellAbility part) {
        final int all = amount(part, "NumDmg", "0");
        int sum = 0;
        for (final Player p : players(part)) {
            sum += hurt(ai, p, all);
        }
        for (final Card c : cards(part)) {
            final Integer share = part.isDividedAsYouChoose() ? part.getDividedValue(c) : Integer.valueOf(all);
            final int n = share == null ? 0 : share;
            final boolean dies = c.isPlaneswalker() && c.getCounters(CounterEnumType.LOYALTY) <= n || LooseEnds.dies(c, n, part.getHostCard());
            final int w = dies ? Trade.value(c) : c.isPlaneswalker() ? 15 * n : 5;
            sum += c.getController().isOpponentOf(ai) ? w : -w;
        }
        return sum;
    }

    /** So much life lost. */
    private static int hurt(final Player ai, final Player p, final int n) {
        if (p.isOpponentOf(ai)) {
            return p.getLife() <= n ? 5000 : 12 * n;
        }
        return p.getLife() <= n ? -5000 : -n * (p.getLife() - n <= 5 ? 30 : 8);
    }

    private static int pumped(final Player ai, final SpellAbility part, final int gain) {
        final int def = part.getParamOrDefault("NumDef", "0").matches("[-+]?\\w+") ? amount(part, "NumDef", "0") : 0;
        int sum = 0;
        for (final Card c : cards(part)) {
            if (c.getController().isOpponentOf(ai)) {
                sum += c.isCreature() && c.getNetToughness() + def <= 0 ? Trade.value(c) : 20;
            } else if (c.isCreature() && c.getNetToughness() + def <= 0) {
                sum -= Trade.value(c);
            } else {
                // it is willing in the combat or in response to something, so that the creature stays alive
                sum += ai.getGame().getStack().isEmpty() && ai.getGame().getCombat() == null ? gain : 40 + Trade.value(c) / 2;
            }
        }
        return sum == 0 ? gain : sum;
    }

    private static int amount(final SpellAbility part, final String param, final String otherwise) {
        return AbilityUtils.calculateAmount(part.getHostCard(), part.getParamOrDefault(param, otherwise), part);
    }

    private static List<Player> players(final SpellAbility part) {
        final List<Player> out = new ArrayList<>();
        if (part.usesTargeting()) {
            part.getTargets().getTargetPlayers().forEach(out::add);
        } else if (part.getApi() != ApiType.DealDamage || part.hasParam("Defined")) {
            out.addAll(AbilityUtils.getDefinedPlayers(part.getHostCard(), part.getParamOrDefault("Defined", "You"), part));
        }
        return out;
    }

    private static CardCollection cards(final SpellAbility part) {
        final CardCollection out = new CardCollection();
        if (part.usesTargeting()) {
            part.getTargets().getTargetCards().forEach(out::add);
        } else if (part.hasParam("Defined")) {
            AbilityUtils.getDefinedCards(part.getHostCard(), part.getParam("Defined"), part).forEach(out::add);
        }
        return out;
    }
}
