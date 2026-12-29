package forge.game.card;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.function.Function;
import java.util.function.Supplier;

import forge.card.CardStateName;
import forge.card.CardTypeView;
import forge.card.mana.ManaCost;
import forge.game.Game;
import forge.game.keyword.KeywordInterface;
import forge.game.player.Player;
import forge.game.replacement.ReplacementEffect;
import forge.game.staticability.StaticAbility;
import forge.game.staticability.StaticAbilityMode;
import forge.game.trigger.Trigger;
import forge.game.zone.Zone;
import forge.item.PaperCard;
import forge.util.MyRandom;

/**
 * Tells which other versions of a deck would have played this very game (sim -simtwins).
 *
 * Versions of a deck that differ by a few cards deal the same library from the same seed, apart from those cards
 * (sim -simslotorder). While a swapped card lies unseen in the library, the two games are the same one unless
 * something asks about that card and would have got another answer. So each watched card of the library carries the
 * cards the other versions ("twins") have in its place. Every question about it is put to them too, and a twin whose
 * answer differs is dropped, as is a twin whose swapped card leaves the library. The twins that are left at the end of
 * the game would have played it move for move.
 *
 * It errs on the side of dropping: an answer it cannot compare counts as different, and so does any change made to a
 * watched card. Nothing here draws from the game's random stream, and the game itself never sees a twin.
 *
 * Two kinds of question get special treatment, because they reach every card of the library all the time. The engine's
 * scans for triggers, replacement effects and static abilities ({@link Game#forEachCardInGame}) are skipped, after a
 * check at the start that neither card has one that works from the library. And a decision that sums up the whole deck
 * (keep this hand? which land first? is this a High Tide deck?) is taken once more for each twin with
 * {@link #decide}, and only its outcome is compared.
 */
public final class LibraryWatch {
    /** What this thread is doing: not asking on behalf of the game (paused), or looking at the library as a twin has it. */
    private static final class Here {
        int paused;
        LibraryWatch viewed;
        int twin;
    }
    private static final ThreadLocal<Here> HERE = ThreadLocal.withInitial(Here::new);
    private static final Object FAILED = new Object();
    private static final boolean TRACE = Boolean.getBoolean("forge.twinTrace");

    private final Player owner;
    private final Game game;
    private final Zone library;
    /** The watched cards by slot; null once nothing can be learnt from the slot any more. */
    private final Card[] cards;
    /** For each slot, the different cards the twins have there. */
    private final Card[][] others;
    /** For each slot and each of its other cards, how many living twins have it. */
    private final int[][] having;
    /** For each twin and slot, the index of its card in {@link #others}, or -1 when it has the game's own card. */
    private final int[][] choice;
    private final boolean[] alive;
    private final String[] lostTo;
    private int left;

    /**
     * @param library the zone, already holding {@code inOrder}
     * @param inOrder the cards of the library, by slot
     * @param twins   the other versions' cards, each by slot
     */
    private LibraryWatch(final Zone library, final List<Card> inOrder, final List<List<PaperCard>> twins, final Player owner) {
        this.owner = owner;
        this.game = owner.getGame();
        this.library = library;
        final int slots = inOrder.size();
        cards = inOrder.toArray(new Card[0]);
        others = new Card[slots][];
        having = new int[slots][];
        choice = new int[twins.size()][slots];
        alive = new boolean[twins.size()];
        lostTo = new String[twins.size()];
        final List<List<PaperCard>> papers = new ArrayList<>();
        for (int s = 0; s < slots; s++) {
            papers.add(new ArrayList<>());
        }
        for (int t = 0; t < choice.length; t++) {
            final List<PaperCard> twin = twins.get(t);
            alive[t] = twin != null && twin.size() == slots;
            if (!alive[t]) {
                lostTo[t] = "another kind of deck";
                continue;
            }
            left++;
            for (int s = 0; s < slots; s++) {
                final PaperCard own = (PaperCard) cards[s].getPaperCard();
                choice[t][s] = -1;
                if (!own.equals(twin.get(s))) {
                    int at = papers.get(s).indexOf(twin.get(s));
                    if (at < 0) {
                        at = papers.get(s).size();
                        papers.get(s).add(twin.get(s));
                    }
                    choice[t][s] = at;
                }
            }
        }
        for (int s = 0; s < slots; s++) {
            final int n = papers.get(s).size();
            others[s] = new Card[n];
            having[s] = new int[n];
            for (int a = 0; a < n; a++) {
                final Card other = CardFactory.getCard(papers.get(s).get(a), owner, cards[s].getId(), game);
                other.setCollectible(true);
                other.setZone(library);
                others[s][a] = other;
            }
            for (int t = 0; t < choice.length; t++) {
                if (alive[t] && choice[t][s] >= 0) {
                    having[s][choice[t][s]]++;
                }
            }
        }
    }

    /** Starts watching the library of {@code owner}; to be called when it is built and nothing has read it yet. */
    public static void start(final Zone library, final List<Card> inOrder, final List<List<PaperCard>> twins, final Player owner) {
        final LibraryWatch watch = new LibraryWatch(library, inOrder, twins, owner);
        watch.game.setLibraryWatch(watch);
        library.setWatch(watch);
        for (int s = 0; s < watch.cards.length; s++) {
            if (watch.others[s].length > 0) {
                watch.cards[s].watch = watch;
                watch.cards[s].slot = s;
            }
        }
        for (int s = 0; s < watch.cards.length; s++) {
            final Card own = watch.cards[s];
            if (own == null || own.watch == null) {
                continue;
            }
            for (int a = 0; a < watch.others[s].length; a++) {
                if (watch.having[s][a] > 0 && (worksFromLibrary(own) || worksFromLibrary(watch.others[s][a]))) {
                    watch.lose(s, a, "works from the library");
                }
            }
        }
        if (watch.left == 0) {
            watch.close();
        }
    }

    /** Whether the engine's scans could find something on this card while it is in the library. */
    private static boolean worksFromLibrary(final Card c) {
        final Here here = HERE.get();
        here.paused++;
        try {
            for (final Trigger t : c.getTriggers()) {
                if (t.zonesCheck(c.getZone()) && !isAboutItself(t.getMapParams())) {
                    return true;
                }
            }
            for (final ReplacementEffect re : c.getReplacementEffects()) {
                if (re.zonesCheck(c.getZone()) && !isAboutItself(re.getMapParams())) {
                    return true;
                }
            }
            for (final StaticAbility st : c.getStaticAbilities()) {
                if (st.zonesCheck() && (st.checkMode(StaticAbilityMode.Continuous) || !isAboutItself(st.getMapParams()))) {
                    return true;
                }
            }
            return !c.getHiddenStaticAbilities().isEmpty() || !c.getStaticCommandList().isEmpty();
        } finally {
            here.paused--;
        }
    }

    /**
     * A trigger or replacement effect that names no zone works in all of them, and then it is about the card itself
     * ("when this enters", "this enters tapped"): it cannot apply before the card moves, which drops the twin anyway.
     */
    private static boolean isAboutItself(final Map<String, String> params) {
        for (final Map.Entry<String, String> e : params.entrySet()) {
            if (e.getKey().startsWith("Valid") && !e.getValue().contains(",")
                    && (e.getValue().equals("Card.Self") || e.getValue().startsWith("Card.Self+") || e.getValue().equals("Spell.Self"))) {
                return true;
            }
        }
        return false;
    }

    /** Whether a question asked now is the game's own, to be put to the twins too. */
    public boolean asking() {
        final Here here = HERE.get();
        return here.paused == 0 && here.viewed == null;
    }

    /** Until {@link #resume}, what this thread asks does not count. */
    public static void pause() {
        HERE.get().paused++;
    }
    public static void resume() {
        HERE.get().paused--;
    }

    /** The answer of a watched card to a question, after comparing it with the answers of the cards in its place. */
    public <T> T answer(final Card card, final String what, final Function<Card, T> question) {
        final Here here = HERE.get();
        final int slot = card.slot;
        boolean done = false;
        here.paused++;
        try {
            final T own = question.apply(card);
            for (int a = 0; a < others[slot].length; a++) {
                if (having[slot][a] > 0) {
                    Object other;
                    try {
                        other = question.apply(others[slot][a]);
                    } catch (final RuntimeException e) {
                        other = FAILED;
                    }
                    if (!same(own, other, 0)) {
                        lose(slot, a, what);
                    }
                }
            }
            done = true;
            return own;
        } finally {
            here.paused--;
            if (!done) {
                changed(card, what);
            }
        }
    }

    /** Whether the card stands for the cards of other versions, and the game is what asks. */
    public static boolean isWatched(final Card card) {
        return card.watch != null && card.watch.asking();
    }

    /** Puts a yes or no question to a card, and if it is watched to the cards in its place. */
    public static boolean ask(final Card card, final String what, final Function<Card, Boolean> question) {
        final LibraryWatch watch = card.watch;
        return watch != null && watch.asking() ? watch.answer(card, what, question) : question.apply(card);
    }

    /** The same for a question to one of the card's states. */
    <T> T answer(final CardState state, final String what, final Function<CardState, T> question) {
        final CardStateName name = state.getStateName();
        final Card card = state.getCard();
        return answer(card, what, c -> question.apply(c == card ? state : c.getState(name)));
    }

    /** The card is no longer what it was dealt as, or something keeps a copy of it: its slot is lost. */
    public void changed(final Card card, final String what) {
        final Here here = HERE.get();
        if (here.viewed != null || cards[card.slot] != card) {
            return;
        }
        for (int a = 0; a < others[card.slot].length; a++) {
            if (having[card.slot][a] > 0) {
                lose(card.slot, a, what);
            }
        }
    }

    /** The card is taken out of the library, so it has been seen. */
    public void left(final Card card) {
        for (final Card c : cards.clone()) {
            if (c != null && c.watch == this && c.getId() == card.getId()) { // it may be a copy that is asked for
                changed(c, "left the library");
            }
        }
    }

    /** The library was replaced: whatever is not in it any more has been seen. */
    public void kept(final Collection<Card> now) {
        for (final Card c : cards.clone()) {
            if (c != null && c.watch == this && !now.contains(c)) {
                changed(c, "left the library");
            }
        }
    }

    /** The deck list itself was read, which says what is in the library without asking its cards. */
    public static void deckRead(final Player owner, final String what) {
        final LibraryWatch watch = owner.getGame().getLibraryWatch();
        if (watch != null && watch.owner == owner && watch.left > 0) {
            watch.lostAll(what);
        }
    }

    /** Nothing about this game can be told for the twins that are left. */
    public void lostAll(final String what) {
        for (int t = 0; t < alive.length; t++) {
            loseTwin(t, what);
        }
    }

    private void lose(final int slot, final int a, final String what) {
        for (int t = 0; t < alive.length; t++) {
            if (alive[t] && choice[t][slot] == a) {
                loseTwin(t, what);
            }
        }
    }

    private void loseTwin(final int t, final String what) {
        if (!alive[t]) {
            return;
        }
        alive[t] = false;
        left--;
        lostTo[t] = TRACE ? what + " | " + caller() : what;
        for (int s = 0; s < cards.length; s++) {
            if (choice[t][s] >= 0 && --having[s][choice[t][s]] == 0) {
                boolean any = false;
                for (final int n : having[s]) {
                    any |= n > 0;
                }
                if (!any && cards[s] != null) {
                    cards[s].watch = null;
                    cards[s] = null;
                }
            }
        }
        if (left == 0) {
            close();
        }
    }

    private void close() {
        library.setWatch(null);
        for (int s = 0; s < cards.length; s++) {
            if (cards[s] != null) {
                cards[s].watch = null;
                cards[s] = null;
            }
        }
    }

    private static String caller() {
        final StringBuilder sb = new StringBuilder();
        int shown = 0;
        for (final StackTraceElement e : new Throwable().getStackTrace()) {
            final String c = e.getClassName();
            if (!c.startsWith("forge.") || c.endsWith("LibraryWatch") || c.endsWith(".Card") || c.endsWith(".CardState")) {
                continue;
            }
            sb.append(c.substring(c.lastIndexOf('.') + 1)).append('.').append(e.getMethodName()).append(':')
                    .append(e.getLineNumber()).append(" < ");
            if (++shown == 4) {
                break;
            }
        }
        return sb.toString();
    }

    /** The twins, counted from 1, that would have played this game. */
    public List<Integer> survivors() {
        final List<Integer> out = new ArrayList<>();
        for (int t = 0; t < alive.length; t++) {
            if (alive[t]) {
                out.add(t + 1);
            }
        }
        return out;
    }

    /** Why each twin was dropped (null for those that were not). */
    public String[] losses() {
        return lostTo.clone();
    }

    /** Passes on the game's random numbers and notes them, so that a decision can be taken again with the same ones. */
    private static final class Noted extends Random {
        private static final long serialVersionUID = 1L;
        private final transient Random stream;
        private final List<Integer> drawn = new ArrayList<>();

        Noted(final Random stream) {
            super(0);
            this.stream = stream;
        }

        @Override
        protected int next(final int bits) {
            final int value = stream.nextInt();
            drawn.add(value);
            return value >>> (32 - bits);
        }
    }

    /** Hands out noted random numbers again; running past the end of them means that the decision went another way. */
    private static final class Repeated extends Random {
        private static final long serialVersionUID = 1L;
        private final transient List<Integer> drawn;
        private int at;

        Repeated(final List<Integer> drawn) {
            super(0);
            this.drawn = drawn;
        }

        @Override
        protected int next(final int bits) {
            final int value = at < drawn.size() ? drawn.get(at) : 0;
            at++;
            return value >>> (32 - bits);
        }

        boolean matched() {
            return at == drawn.size();
        }
    }

    /**
     * A decision that depends on the library as a whole, taken by the game and then once more for every twin with its
     * own cards in the library and the same random numbers. It must not change anything. A twin that decides otherwise
     * is dropped, or that draws more or fewer random numbers on the way.
     */
    public static <T> T decide(final Player owner, final String what, final Supplier<T> decision) {
        final LibraryWatch watch = owner == null ? null : owner.getGame().getLibraryWatch();
        if (watch == null || watch.left == 0 || !watch.asking()) {
            return decision.get();
        }
        final Here here = HERE.get();
        final Random stream = MyRandom.getRandom();
        final Noted noted = new Noted(stream);
        boolean done = false;
        final T own;
        here.paused++;
        try {
            MyRandom.setRandom(noted);
            own = decision.get();
            done = true;
        } finally {
            MyRandom.setRandom(stream);
            here.paused--;
            if (!done) {
                watch.lostAll(what);
            }
        }
        for (int t = 0; t < watch.alive.length && watch.left > 0; t++) {
            if (!watch.alive[t]) {
                continue;
            }
            final Repeated again = new Repeated(noted.drawn);
            Object other;
            here.viewed = watch;
            here.twin = t;
            try {
                MyRandom.setRandom(again);
                other = decision.get();
            } catch (final RuntimeException e) {
                other = FAILED;
            } finally {
                MyRandom.setRandom(stream);
                here.viewed = null;
            }
            if (!again.matched() || !same(own, other, 0)) {
                watch.loseTwin(t, what);
            }
        }
        return own;
    }

    /** A card that a decision is about has been seen, if it was still in the library: {@link #decide} cannot swap it. */
    public static void seen(final Card card) {
        if (card != null && card.watch != null && card.watch.asking()) {
            card.watch.changed(card, "looked at");
        }
    }

    /** The library as this thread should see it: a twin's while a decision is taken for one, else null. */
    public CardCollection viewed(final CardCollection real) {
        final Here here = HERE.get();
        if (here.viewed != this) {
            return null;
        }
        final CardCollection out = new CardCollection();
        for (final Card c : real) {
            final int a = c.watch == this ? choice[here.twin][c.slot] : -1;
            out.add(a >= 0 ? others[c.slot][a] : c);
        }
        return out;
    }

    private static final int MAX_DEPTH = 6;

    /** Whether two answers mean the same. When in doubt, no. */
    private static boolean same(final Object a, final Object b, final int depth) {
        if (a == b) {
            return true;
        }
        if (a == null || b == null || depth > MAX_DEPTH) {
            return false;
        }
        if (a instanceof Card && b instanceof Card) {
            return ((Card) a).getId() == ((Card) b).getId();
        }
        if (a instanceof CardTypeView && b instanceof CardTypeView || a instanceof ManaCost && b instanceof ManaCost) {
            return a.toString().equals(b.toString());
        }
        if (a instanceof KeywordInterface && b instanceof KeywordInterface) {
            return ((KeywordInterface) a).getOriginal().equals(((KeywordInterface) b).getOriginal());
        }
        if (a instanceof Map && b instanceof Map) {
            return a.equals(b);
        }
        if (a instanceof Iterable && b instanceof Iterable && !(a instanceof Enum)) {
            final Iterator<?> i = ((Iterable<?>) a).iterator();
            final Iterator<?> j = ((Iterable<?>) b).iterator();
            while (i.hasNext() && j.hasNext()) {
                if (!same(i.next(), j.next(), depth + 1)) {
                    return false;
                }
            }
            return !i.hasNext() && !j.hasNext();
        }
        if (a.getClass() != b.getClass()) {
            return false;
        }
        if (a instanceof CharSequence || a instanceof Number || a instanceof Boolean || a instanceof Character || a instanceof Enum) {
            return a.equals(b);
        }
        // a plan for the deck is a plain holder of values: compare those
        return a.getClass().getName().startsWith("forge.ai.simulation.") && sameFields(a, b, depth);
    }

    private static boolean sameFields(final Object a, final Object b, final int depth) {
        try {
            for (final java.lang.reflect.Field f : a.getClass().getDeclaredFields()) {
                if (!java.lang.reflect.Modifier.isStatic(f.getModifiers())) {
                    f.setAccessible(true);
                    if (!same(f.get(a), f.get(b), depth + 1)) {
                        return false;
                    }
                }
            }
            return true;
        } catch (final ReflectiveOperationException e) {
            return false;
        }
    }
}
