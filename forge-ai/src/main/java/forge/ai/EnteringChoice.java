package forge.ai;

import forge.game.ability.ApiType;
import forge.game.card.Card;
import forge.game.card.CardCollection;
import forge.game.card.CardLists;
import forge.game.card.CounterEnumType;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.zone.ZoneType;

import java.util.List;

/**
 * "As this enters, choose one": the Sieges of Tarkir: Dragonstorm and a few more, whose scripts do not say which. The AI
 * took a choice it had no advice for as a reason not to cast the card at all.
 */
public final class EnteringChoice {
    private EnteringChoice() {
    }

    /** A choice that decides what the permanent does from then on, made by the player it enters under. */
    public static boolean isOne(final SpellAbility sa) {
        return sa.getApi() == ApiType.GenericChoice && !sa.usesTargeting() && !sa.hasParam("AILogic") && !sa.isActivatedAbility()
                && (sa.hasParam("SetChosenMode") || sa.getAdditionalAbilityList("Choices").stream().allMatch(c -> c.getApi() == ApiType.StoreSVar
                || c.getApi() == ApiType.Bookkeeping));
    }

    public static SpellAbility choose(final Player ai, final Card host, final List<SpellAbility> options) {
        final int creatures = ai.getCreaturesInPlay().size();
        final boolean second;
        switch (host.getName()) {
        case "Archangel of Strife": // war: +3/+0, or peace: +0/+3
            second = creatures < ai.getWeakestOpponent().getCreaturesInPlay().size();
            break;
        case "Frostcliff Siege": // a card for each attack that gets through, or +1/+0, trample and haste
            second = creatures >= 3;
            break;
        case "Glacierwood Siege": // mill four for each instant or sorcery, or lands from the graveyard
            second = ai.getCardsIn(ZoneType.Graveyard).anyMatch(Card::isLand);
            break;
        case "Hollowmurk Siege": // a card when a counter is put on a creature, or a counter for each attack
            second = CardLists.count(ownCards(ai), c -> c != host && putsCounters(c)) < 2;
            break;
        case "The Marvelous Scientist": // as big as each creature spell, or 2 damage for each instant and sorcery
            second = CardLists.count(ownCards(ai), c -> c.isInstant() || c.isSorcery())
                    >= CardLists.count(ownCards(ai), c -> c != host && c.isCreature());
            break;
        case "Rick, Steadfast Leader": // first strike and vigilance, vigilance and lifelink, or first strike and lifelink
            return options.get(options.size() - 1);
        default:
            second = false;
            break;
        }
        return options.get(second && options.size() > 1 ? 1 : 0);
    }

    /** Whether most of what the opponent has shown so far has an odd mana value. Lands are not cast. */
    static boolean oddIsLikelier(final Player ai) {
        int odd = 0;
        for (final Card c : ai.getOpponents().getCardsIn(List.of(ZoneType.Battlefield, ZoneType.Graveyard, ZoneType.Command))) {
            if (!c.isLand() && !c.isToken() && c.getCMC() > 0) {
                odd += c.getCMC() % 2 == 1 ? 1 : -1;
            }
        }
        return odd > 0;
    }

    private static CardCollection ownCards(final Player ai) {
        return new CardCollection(ai.getCardsIn(List.of(ZoneType.Battlefield, ZoneType.Hand, ZoneType.Graveyard)));
    }

    private static boolean putsCounters(final Card c) {
        return c.getSpellAbilities().anyMatch(sa -> puts(sa)) || c.getTriggers().anyMatch(t -> puts(t.ensureAbility()));
    }

    private static boolean puts(final SpellAbility root) {
        for (SpellAbility sa = root; sa != null; sa = sa.getSubAbility()) {
            if ((sa.getApi() == ApiType.PutCounter || sa.getApi() == ApiType.PutCounterAll)
                    && CounterEnumType.P1P1.name().equals(sa.getParam("CounterType"))) {
                return true;
            }
        }
        return false;
    }
}
