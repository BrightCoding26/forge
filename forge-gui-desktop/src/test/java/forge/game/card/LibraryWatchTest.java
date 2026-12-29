package forge.game.card;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import org.testng.annotations.Test;

import forge.ai.AITest;
import forge.game.Game;
import forge.game.player.Player;
import forge.game.zone.PlayerZone;
import forge.game.zone.ZoneType;
import forge.item.PaperCard;
import forge.model.FModel;
import forge.util.MyRandom;
import forge.util.Visitor;

import static org.testng.Assert.assertEquals;

/** Which other versions of a deck would have played the same game (sim -simtwins). */
public class LibraryWatchTest extends AITest {
    private static final String[] DECK = { "Grizzly Bears", "Forest", "Shock", "Island" };

    private Game game;
    private Player player;
    private List<Card> library;

    /** Watches the library of {@link #DECK}, each twin having another card in the slot it names. */
    private void watch(final Object... slotsAndCards) {
        game = initAndCreateGame();
        player = game.getPlayers().get(1);
        final PlayerZone zone = player.getZone(ZoneType.Library);
        library = new ArrayList<>();
        final List<PaperCard> papers = new ArrayList<>();
        for (final String name : DECK) {
            papers.add(paper(name));
            final Card card = Card.fromPaperCard(paper(name), player);
            library.add(card);
            zone.add(card);
        }
        final List<List<PaperCard>> twins = new ArrayList<>();
        for (int i = 0; i < slotsAndCards.length; i += 2) {
            final List<PaperCard> twin = new ArrayList<>(papers);
            twin.set((Integer) slotsAndCards[i], paper((String) slotsAndCards[i + 1]));
            twins.add(twin);
        }
        LibraryWatch.start(zone, library, twins, player);
    }

    private static PaperCard paper(final String name) {
        return FModel.getMagicDb().getCommonCards().getCard(name);
    }

    private void left(final Integer... twins) {
        assertEquals(game.getLibraryWatch().survivors(), Arrays.asList(twins));
    }

    @Test
    public void aTwinIsKeptUntilItsCardWouldAnswerOtherwise() {
        watch(0, "Runeclaw Bear", 0, "Hill Giant", 2, "Lightning Bolt");
        library.get(0).isCreature();
        library.get(1).getCMC();
        left(1, 2, 3);
        library.get(0).getCMC(); // 2, 2 and 4
        left(1, 3);
        library.get(0).getName();
        left(3);
    }

    @Test
    public void aCardThatLeavesTheLibraryHasBeenSeen() {
        watch(0, "Runeclaw Bear", 2, "Lightning Bolt");
        game.getAction().moveToHand(library.get(0), null);
        left(2);
        game.getAction().moveToHand(library.get(1), null); // both have this one
        left(2);
    }

    /** A random choice from a list sorted by the text of its cards depends on every name in it. */
    @Test
    public void theTextOfACardCountsAsAnAnswer() {
        watch(0, "Runeclaw Bear", 2, "Lightning Bolt");
        final List<Card> sorted = new ArrayList<>(library);
        Collections.sort(sorted, (a, b) -> a.toString().compareTo(b.toString()));
        left();
    }

    @Test
    public void theViewOfACardCanBeReadFromAnywhereSoItCountsAsSeen() {
        watch(0, "Runeclaw Bear");
        library.get(0).getView();
        left();
    }

    /** The engine's scans of the library don't count, so a card they could find something on is dropped at the start. */
    @Test
    public void aCardThatWorksFromTheLibraryIsNeverATwin() {
        watch(0, "Runeclaw Bear", 0, "Tarmogoyf");
        left(1);
        game.forEachCardInGame(new Visitor<Card>() {
            @Override
            public boolean visit(final Card c) {
                c.getName();
                return true;
            }
        });
        left(1);
    }

    @Test
    public void aDecisionAboutTheWholeDeckOnlyCountsByItsOutcome() {
        watch(1, "Plains", 1, "Hill Giant");
        final int lands = LibraryWatch.decide(player, "lands", () -> {
            int n = 0;
            for (final Card c : player.getCardsIn(ZoneType.Library)) {
                c.getName();
                n += c.isLand() ? 1 : 0;
            }
            return n;
        });
        assertEquals(lands, 2);
        left(1);
    }

    @Test
    public void aDecisionGetsTheSameRandomNumbersAndLeavesTheGameItsOwn() {
        watch(1, "Plains", 1, "Hill Giant");
        MyRandom.setRandom(new java.util.Random(5));
        final int first = MyRandom.getRandom().nextInt(1000);
        final int second = MyRandom.getRandom().nextInt(1000);
        MyRandom.setRandom(new java.util.Random(5));
        final int drawn = LibraryWatch.decide(player, "one draw", () -> MyRandom.getRandom().nextInt(1000));
        assertEquals(drawn, first);
        assertEquals(MyRandom.getRandom().nextInt(1000), second);
        left(1, 2);
        LibraryWatch.decide(player, "a draw for a land only", () -> {
            if (library.get(1).isLand() && player.getCardsIn(ZoneType.Library).get(1).isLand()) {
                MyRandom.getRandom().nextInt(1000);
            }
            return true;
        });
        left(1);
    }

    @Test
    public void readingTheDeckListOrChangingACardEndsIt() {
        watch(0, "Runeclaw Bear", 2, "Lightning Bolt");
        library.get(0).setText("another text");
        left(2);
        LibraryWatch.deckRead(player, "the list");
        left();
    }
}
