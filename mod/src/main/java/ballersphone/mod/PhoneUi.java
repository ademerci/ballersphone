package ballersphone.mod;

import ballersphone.mod.Phone.*;

import java.awt.*;
import java.awt.geom.*;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.List;

/** Zeichnet die Oberfläche mit Java2D in logischen Punkten und merkt sich die klickbaren Flächen. */
final class PhoneUi {
    static final int W = 270, H = 560, SCALE = 2, PX_W = W * SCALE, PX_H = H * SCALE, RADIUS = 38;
    static final int BEZEL = 7, L = 22, R = W - 22, TOP = 48, BOTTOM = H - 34;
    // Nachthimmel, Sonne, Gras, Redstone: dieselben Werte stehen in docs/style.css.
    private static final Color BG = new Color(0x1a1d40), CARD = new Color(0x2c3168), TEXT = new Color(0xfff7e3),
            DIM = new Color(0xbcc0ea), GREEN = new Color(0x34d17a), RED = new Color(0xff5a5f), SUN = new Color(0xffd23f),
            INK = new Color(0x14163a), GLASS = new Color(20, 22, 58, 215), OFF = new Color(0x6a6f9c);
    /** Startbild aus Rechtecken {x, y, b, h, Farbe}; dieselbe Liste steht als SVG in docs/index.html. */
    private static final int[][] SCENE = {
            {0, 0, 270, 150, 0x1a1d40}, {0, 150, 270, 40, 0x2a2260}, {0, 190, 270, 35, 0x47297a}, {0, 225, 270, 30, 0x74307f},
            {0, 255, 270, 25, 0xad3c7c}, {0, 280, 270, 20, 0xe2566d}, {0, 300, 270, 20, 0xff8a5c}, {0, 320, 270, 20, 0xffbe55},
            {188, 70, 3, 3, 0xfff7e3}, {238, 50, 3, 3, 0xfff7e3}, {226, 128, 3, 3, 0xfff7e3}, {60, 176, 3, 3, 0xfff7e3},
            {22, 196, 3, 3, 0xfff7e3}, {120, 190, 3, 3, 0xfff7e3},
            {166, 256, 64, 64, 0xfff0a8},
            {0, 306, 50, 34, 0x5a2d74}, {50, 296, 40, 44, 0x5a2d74}, {90, 312, 60, 28, 0x5a2d74}, {150, 322, 50, 18, 0x5a2d74},
            {200, 304, 70, 36, 0x5a2d74},
            {0, 330, 30, 230, 0x14163a}, {30, 340, 70, 220, 0x14163a}, {100, 326, 40, 234, 0x14163a}, {140, 336, 80, 224, 0x14163a},
            {220, 328, 50, 232, 0x14163a}};
    private static BufferedImage wallpaper;
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm"), DAY = DateTimeFormatter.ofPattern("dd.MM.");

    private record Hit(double x, double y, double w, double h, Runnable action) {}

    private static final BufferedImage IMG = new BufferedImage(PX_W, PX_H, BufferedImage.TYPE_INT_ARGB);
    private static final List<Hit> HITS = new ArrayList<>();
    private static final Map<Page, BufferedImage> RECENT = new LinkedHashMap<>();
    private static Graphics2D g;

    private PhoneUi() {}

    static void click(double x, double y) {
        for (int i = HITS.size() - 1; i >= 0; i--) {
            Hit h = HITS.get(i);
            if (x >= h.x && y >= h.y && x <= h.x + h.w && y <= h.y + h.h) {
                h.action.run();
                Phone.dirty = true;
                return;
            }
        }
    }

    /** Verkleinertes Bild der verlassenen Seite für die Übersicht der letzten Apps. */
    static void remember(Page p) {
        if (p == Page.HOME || p == Page.RECENTS || p == Page.CALL) return;
        BufferedImage small = new BufferedImage(PX_W / 3, PX_H / 3, BufferedImage.TYPE_INT_ARGB);
        Graphics2D s = small.createGraphics();
        s.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        s.drawImage(IMG, 0, 0, small.getWidth(), small.getHeight(), null);
        s.dispose();
        RECENT.remove(p);
        RECENT.put(p, small);
        if (RECENT.size() > 4) RECENT.remove(RECENT.keySet().iterator().next());
    }

    static int[] paint() {
        HITS.clear();
        g = IMG.createGraphics();
        g.setBackground(new Color(0, true));
        g.clearRect(0, 0, PX_W, PX_H);
        g.scale(SCALE, SCALE);
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        round(0, 0, W, H, RADIUS, new Color(0x0a0b0e));
        round(BEZEL, BEZEL, W - 2 * BEZEL, H - 2 * BEZEL, RADIUS - BEZEL, BG);
        Shape glass = new RoundRectangle2D.Double(BEZEL, BEZEL, W - 2 * BEZEL, H - 2 * BEZEL, 2 * (RADIUS - BEZEL), 2 * (RADIUS - BEZEL));
        g.setClip(glass);
        switch (Phone.page) {
            case HOME -> home();
            case CALLS -> calls();
            case CHATS -> chats();
            case CHAT -> chat();
            case FRIENDS -> friends();
            case PICK -> pick();
            case LINK -> link();
            case CALL -> call();
            case RECENTS -> recents();
            case REELS -> reels();
            case COMMENTS -> comments();
            case RECORD -> record();
            case MIC -> microphones();
        }
        g.setClip(glass);
        if (Phone.inCall() && Phone.page != Page.CALL) {
            round(L, 34, R - L, 20, 5, GREEN);
            center(fit(Phone.callTitle(), 110, font(11, true)) + " · Zurück zum Anruf", W / 2, 48, font(11, true), INK);
            hit(L, 32, R - L, 24, () -> Phone.go(Page.CALL));
        }
        text(TIME.format(LocalTime.now()), 32, 27, font(12, true), TEXT);
        round(W / 2 - 32, 13, 64, 18, 9, Color.BLACK);
        if (Phone.banner != null && Phone.open) banner();
        // Strich unten: zur Startseite; Symbol rechts: letzte Apps.
        round(W / 2 - 42, H - 18, 84, 4, 2, new Color(255, 255, 255, 170));
        hit(W / 2 - 60, H - 30, 120, 26, () -> Phone.go(Page.HOME));
        g.setColor(DIM);
        g.setStroke(new BasicStroke(1.4f));
        g.draw(new RoundRectangle2D.Double(R - 24, H - 24, 9, 9, 3, 3));
        g.draw(new Line2D.Double(R - 12, H - 23, R - 12, H - 16));
        hit(R - 34, H - 32, 34, 26, () -> Phone.go(Page.RECENTS));
        g.dispose();
        return ((DataBufferInt) IMG.getRaster().getDataBuffer()).getData().clone();
    }

    private static void home() {
        wallpaper();
        text(TIME.format(LocalTime.now()), L, 114, font(56, true), TEXT);
        text(DateTimeFormatter.ofPattern("EEEE, d. MMMM", Locale.GERMAN).format(LocalDate.now()), L + 2, 137, font(13, true), TEXT);
        long unread = Phone.contacts.keySet().stream().filter(Phone::unread).count();
        app(0, "Telefon", GREEN, 'p', 0, Page.CALLS);
        app(1, "Nachrichten", SUN, 'm', unread, Page.CHATS);
        long requests = Phone.contacts.values().stream().filter(c -> c.status().equals("incoming")).count();
        app(2, "Freunde", new Color(0xff9a4d), 'u', requests, Page.FRIENDS);
        app(3, "Koppeln", new Color(0xb48cff), 'l', 0, Page.LINK);
        app(4, "Reels", new Color(0xff7aa8), 'r', 0, Page.REELS);
        app(5, "Mikrofon", new Color(0x5fd8f0), 'a', 0, Page.MIC);
    }

    private static void wallpaper() {
        if (wallpaper == null) {
            wallpaper = new BufferedImage(PX_W, PX_H, BufferedImage.TYPE_INT_RGB);
            Graphics2D w = wallpaper.createGraphics();
            w.scale(SCALE, SCALE);
            for (int[] r : SCENE) {
                w.setColor(new Color(r[4]));
                w.fillRect(r[0], r[1], r[2], r[3]);
            }
            w.dispose();
        }
        g.drawImage(wallpaper, 0, 0, W, H, null);
    }

    private static void app(int i, String label, Color c, char icon, long badge, Page p) {
        int x = 20 + i % 4 * 59, y = H - 130 - i / 4 * 88;
        key(x, y, 52, 52, 9, c);
        icon(icon, x + 26, y + 26, 26, INK);
        center(label, x + 26, y + 68, font(11, true), TEXT);
        if (badge > 0) {
            round(x + 40, y - 6, 18, 18, 5, RED);
            center("" + Math.min(badge, 99), x + 49, y + 7, font(11, true), Color.WHITE);
        }
        hit(x - 3, y - 6, 58, 80, () -> Phone.go(p));
    }

    private static void microphones() {
        title("Mikrofon", null);
        List<String> names = new ArrayList<>(Media.mics);
        names.addFirst("");
        if (!names.contains(Media.micName)) names.add(Media.micName);
        double y = list(names.size() * 46);
        for (String n : names) {
            boolean on = n.equals(Media.micName);
            text(fit(n.isEmpty() ? "Standard" : n, 200, font(13, true)), L, y + 18, font(13, true), TEXT);
            text(n.isEmpty() ? "das in Windows eingestellte" : Media.mics.contains(n) ? "angeschlossen" : "nicht gefunden, Standard wird benutzt",
                    L, y + 32, font(11, true), DIM);
            round(R - 22, y + 10, 20, 20, 5, on ? SUN : CARD);
            if (on) icon('h', R - 12, y + 20, 14, INK);
            hit(L, y, R - L, 44, () -> Media.selectMic(n));
            y += 46;
        }
    }

    private static void reels() {
        Reels.Info r = Reels.current();
        g.setColor(Color.BLACK);
        g.fillRect(0, 0, W, H);
        if (r == null) {
            title("Reels", null);
            button('+', R - 15, TOP + 22, 14, CARD, Color.WHITE, () -> Phone.go(Page.RECORD));
            if (!Reels.loaded) return;
            center("Noch keine Reels", W / 2, H / 2 - 40, font(15, true), TEXT);
            center("Hier siehst du deine und die deiner Freunde.", W / 2, H / 2 - 20, font(11, true), DIM);
            pill("Reel aufnehmen", H / 2, SUN, () -> Phone.go(Page.RECORD));
            return;
        }
        if (Reels.shown != null) cover(Reels.shown, 0, 0, W, H, false);
        else center(Phone.inCall() ? "Reels pausieren im Anruf" : "Lädt …", W / 2, H / 2, font(12, false), DIM);
        hit(0, 90, W, H - 130, () -> Reels.paused = !Reels.paused);
        if (Reels.paused) icon('P', W / 2, H / 2, 60, new Color(255, 255, 255, 200));
        shade();
        title("Reels", null);
        button('+', R - 15, TOP + 22, 14, GLASS, Color.WHITE, () -> Phone.go(Page.RECORD));
        side('H', H - 220, r.liked() ? RED : Color.WHITE, "" + r.likes(), Reels::like);
        side('m', H - 170, Color.WHITE, "" + r.comments(), Reels::openComments);
        if (r.by().id().equals(Phone.me))
            side('x', H - 120, Color.WHITE, Reels.deleting == r.id() ? "Löschen?" : "Löschen", Reels::delete);
        List<String> lines = wrap(r.caption(), 175, font(12, false));
        int n = Math.min(3, lines.size()), y = BOTTOM - 18 - n * 14;
        avatar(r.by().id(), L + 13, y - 10, 13);
        text(fit(r.by().id().equals(Phone.me) ? "Du" : r.by().name(), 110, font(13, true)), L + 33, y - 6, font(13, true), Color.WHITE);
        for (int i = 0; i < n; i++) text(i == 2 && lines.size() > 3 ? fit(lines.get(i) + " ………", 175, font(12, false)) : lines.get(i), L, y + 20 + i * 14, font(12, false), Color.WHITE);
        text(when(r.time()), L + 33, y + 5, font(10, true), TEXT);
    }

    /** Dunkler Verlauf oben und unten, damit Schrift auf dem Bild lesbar bleibt. */
    private static void shade() {
        g.setPaint(new GradientPaint(0, 0, new Color(0, 0, 0, 150), 0, 130, new Color(0, true)));
        g.fillRect(0, 0, W, 130);
        g.setPaint(new GradientPaint(0, H - 190, new Color(0, true), 0, H, new Color(0, 0, 0, 190)));
        g.fillRect(0, H - 190, W, 190);
    }

    private static void side(char icon, int y, Color c, String label, Runnable r) {
        icon(icon, R - 10, y, 24, c);
        center(label, R - 10, y + 24, font(10, true), Color.WHITE);
        hit(R - 34, y - 16, 48, 44, r);
    }

    private static void comments() {
        title("Kommentare", Page.REELS);
        double height = 0;
        for (Reels.Comment c : Reels.comments) height += 30 + wrap(c.text(), 180, font(12, false)).size() * 14;
        Shape old = g.getClip();
        double y = list(height + 44);
        g.setClip(old);
        g.clipRect(0, TOP + 44, W, BOTTOM - TOP - 84);
        if (Reels.comments.isEmpty()) text("Schreib den ersten Kommentar.", L, y + 14, font(12, false), DIM);
        for (Reels.Comment c : Reels.comments) {
            avatar(c.by().id(), L + 13, y + 15, 13);
            text(fit(c.by().id().equals(Phone.me) ? "Du" : c.by().name(), 130, font(12, true)), L + 34, y + 12, font(12, true), TEXT);
            right(when(c.time()), R, y + 12, font(10, true), DIM);
            for (String s : wrap(c.text(), 180, font(12, false))) text(s, L + 34, (y += 14) + 12, font(12, false), TEXT);
            y += 30;
        }
        g.setClip(old);
        input("Kommentar", BOTTOM - 31);
        button('s', R - 14, BOTTOM - 17, 14, SUN, INK, Phone::submit);
    }

    /** Einzeiliges Eingabefeld, zeigt bei langem Text das Ende. */
    private static void input(String hint, double y) {
        round(L, y, R - L - 36, 29, 7, CARD);
        List<String> lines = wrap(Phone.draft, 160, font(12, false));
        boolean blink = System.currentTimeMillis() / 500 % 2 == 0;
        text(Phone.draft.isEmpty() ? hint : lines.getLast() + (blink ? "|" : ""), L + 12, y + 19, font(12, false), Phone.draft.isEmpty() ? DIM : TEXT);
    }

    private static void record() {
        boolean running = Reels.running(), done = Reels.recorded != null;
        BufferedImage img = done ? Reels.shown : PhoneCamera.preview;
        g.setColor(Color.BLACK);
        g.fillRect(0, 0, W, H);
        if (img != null) cover(img, 0, 0, W, H, !done && Phone.frontCamera);
        shade();
        if (done) {
            title("Neues Reel", null);
            input("Beschreibung", BOTTOM - 84);
            half("Verwerfen", L, 109, GLASS, Reels::discard);
            half(Reels.posting ? "Wird gepostet …" : "Posten", L + 117, 109, SUN, Phone::submit);
            return;
        }
        if (running) {
            double part = Math.min(1, Reels.recordedMs() / (double) Reels.MAX_MS);
            round(L, TOP + 6, R - L, 4, 2, new Color(255, 255, 255, 90));
            round(L, TOP + 6, (R - L) * part, 4, 2, RED);
            center(clock(Reels.recordedMs() / 1000), W / 2, TOP + 30, font(15, true), Color.WHITE);
            round(L + 14, H - 165, R - L - 28, 36, 6, GLASS);
            center("Handy schließen und loslaufen,", W / 2, H - 150, font(11, true), Color.WHITE);
            center("die Aufnahme läuft weiter.", W / 2, H - 137, font(11, true), Color.WHITE);
        } else {
            title("Aufnehmen", Page.REELS);
            button(Phone.muted ? 'M' : 'a', W / 2.0 - 70, H - 90, 18, Phone.muted ? GLASS : TEXT,
                    Phone.muted ? Color.WHITE : INK, () -> Phone.muted = !Phone.muted);
            center(Phone.muted ? "Mikro aus" : "Mikro an", W / 2 - 70, H - 60, font(10, true), TEXT);
            button('f', W / 2.0 + 70, H - 90, 18, GLASS, Color.WHITE, () -> Phone.frontCamera = !Phone.frontCamera);
            center("Drehen", W / 2 + 70, H - 60, font(10, true), TEXT);
        }
        circle(W / 2.0, H - 90, 30, Color.WHITE);
        circle(W / 2.0, H - 90, 27, Color.BLACK);
        if (running) round(W / 2.0 - 11, H - 101, 22, 22, 5, RED);
        else circle(W / 2.0, H - 90, 24, RED);
        hit(W / 2.0 - 32, H - 122, 64, 64, running ? Reels::stop : Reels::record);
    }

    private static void calls() {
        title("Telefon", null);
        button('g', R - 15, TOP + 22, 14, CARD, GREEN, () -> Phone.go(Page.PICK));
        List<Contact> people = friendList();
        double y = list(people.size() * 46 + 60 + Phone.calls.size() * 42);
        if (people.isEmpty()) {
            text("Füge zuerst Freunde hinzu.", L, y + 14, font(12, false), DIM);
            y += 20;
        }
        for (Contact c : people) {
            avatar(c.id(), L + 16, y + 20, 16);
            presence(L + 28, y + 32, c.online());
            text(fit(c.name(), 110, font(13, true)), L + 42, y + 18, font(13, true), TEXT);
            text(c.online() ? "online" : "offline", L + 42, y + 32, font(11, true), DIM);
            button('p', R - 58, y + 20, 14, CARD, GREEN, () -> Phone.dial(List.of(c.id()), false));
            button('v', R - 18, y + 20, 14, CARD, GREEN, () -> Phone.dial(List.of(c.id()), true));
            y += 46;
        }
        text("Verlauf", L, y + 24, font(12, true), DIM);
        y += 40;
        for (CallLog c : Phone.calls.reversed()) {
            boolean outgoing = c.out(), missed = !c.result().equals("done");
            String who = String.join(", ", c.with().stream().map(Peer::name).toList());
            text(fit(who, 150, font(13, true)), L, y + 12, font(13, true), missed && !outgoing ? RED : TEXT);
            String what = (outgoing ? "Ausgehend" : missed ? "Verpasst" : "Eingehend") + (c.video() ? " · Video" : "");
            text(missed ? what : what + " · " + clock(c.seconds()), L, y + 26, font(11, true), DIM);
            right(when(c.time()), R, y + 14, font(11, true), DIM);
            hit(L, y - 4, R - L, 38, () -> Phone.dial(c.with().stream().map(Peer::id).toList(), c.video()));
            y += 42;
        }
    }

    private static void chats() {
        title("Nachrichten", null);
        Map<String, Msg> last = new HashMap<>();
        for (Msg m : Phone.messages) last.put(m.from().equals(Phone.me) ? m.to() : m.from(), m);
        List<Contact> people = friendList();
        people.sort(Comparator.comparingLong(c -> last.containsKey(c.id()) ? -last.get(c.id()).time() : 0));
        double y = list(people.size() * 52);
        if (people.isEmpty()) text("Füge zuerst Freunde hinzu.", L, y + 14, font(12, false), DIM);
        for (Contact c : people) {
            Msg m = last.get(c.id());
            boolean unread = Phone.unread(c.id());
            avatar(c.id(), L + 18, y + 22, 18);
            presence(L + 31, y + 36, c.online());
            text(fit(c.name(), 120, font(13, true)), L + 46, y + 19, font(13, true), TEXT);
            text(fit(m == null ? "Schreib die erste Nachricht" : m.text(), 160, font(12, false)), L + 46, y + 34, font(12, unread), unread ? TEXT : DIM);
            if (m != null) right(when(m.time()), R, y + 18, font(11, true), DIM);
            if (unread) round(R - 10, y + 25, 10, 10, 3, SUN);
            hit(L, y, R - L, 50, () -> Phone.chat(c.id()));
            y += 52;
        }
    }

    private static void chat() {
        String id = Phone.chatPeer;
        title(fit(Phone.name(id), 105, font(19, true)), Page.CHATS);
        button('p', R - 50, TOP + 22, 13, CARD, GREEN, () -> Phone.dial(List.of(id), false));
        button('v', R - 15, TOP + 22, 13, CARD, GREEN, () -> Phone.dial(List.of(id), true));
        List<String> draft = wrap(Phone.draft, 170, font(12, false));
        int lines = Math.max(1, Math.min(4, draft.size()));
        double boxH = 14 + lines * 15, boxY = BOTTOM - boxH - 2, y = boxY - 10;
        Shape old = g.getClip();
        g.clipRect(0, TOP + 44, W, (int) boxY - TOP - 48);
        List<Msg> own = Phone.messages.stream().filter(m -> m.from().equals(id) || m.to().equals(id)).toList();
        double height = 0;
        for (Msg m : own) height += bubbleHeight(m);
        Phone.scroll = Math.min(Phone.scroll, Math.max(0, height - (y - TOP - 50)));
        y += Phone.scroll;
        for (Msg m : own.reversed()) {
            double h = bubbleHeight(m);
            y -= h;
            if (y < boxY && y + h > TOP + 40) bubble(m, y, h - 16);
        }
        g.setClip(old);
        round(L, boxY, R - L - 36, boxH, 7, CARD);
        boolean blink = System.currentTimeMillis() / 500 % 2 == 0;
        if (Phone.draft.isEmpty()) {
            text("Nachricht", L + 12, boxY + 18, font(12, false), DIM);
        } else {
            for (int i = 0; i < lines; i++)
                text(draft.get(draft.size() - lines + i) + (i == lines - 1 && blink ? "|" : ""), L + 12, boxY + 18 + i * 15, font(12, false), TEXT);
        }
        button('s', R - 14, BOTTOM - 17, 14, SUN, INK, Phone::submit);
    }

    private static void friends() {
        title("Freunde", null);
        round(L, TOP + 46, R - L - 36, 29, 7, CARD);
        boolean blink = System.currentTimeMillis() / 500 % 2 == 0;
        text(Phone.draft.isEmpty() ? "Minecraft-Name" : fit(Phone.draft, 160, font(12, false)) + (blink ? "|" : ""), L + 12, TOP + 65, font(12, false), Phone.draft.isEmpty() ? DIM : TEXT);
        button('+', R - 14, TOP + 60, 14, SUN, INK, Phone::submit);
        List<Contact> people = new ArrayList<>(Phone.contacts.values());
        people.sort(Comparator.comparing((Contact c) -> !c.status().equals("incoming")).thenComparing(c -> c.name().toLowerCase(Locale.ROOT)));
        double y = list(40 + people.size() * 46) + 40;
        g.clipRect(0, TOP + 80, W, BOTTOM - TOP - 80);
        if (people.isEmpty())
            for (String s : wrap("Gib den Minecraft-Namen ein. Ihr könnt euch anrufen und schreiben, sobald ihr euch gegenseitig hinzugefügt habt.", R - L, font(12, false)))
                text(s, L, y += 17, font(12, false), DIM);
        for (Contact c : people) {
            boolean incoming = c.status().equals("incoming");
            avatar(c.id(), L + 16, y + 20, 16);
            text(fit(c.name(), 105, font(13, true)), L + 42, y + 18, font(13, true), TEXT);
            text(incoming ? "will dein Freund sein" : c.friend() ? c.online() ? "online" : "offline" : "angefragt", L + 42, y + 32, font(11, true), DIM);
            if (incoming) button('+', R - 50, y + 16, 13, GREEN, INK, () -> Net.send("accept_contact", "id", c.id()));
            button('x', R - 15, y + 16, 13, CARD, RED, () -> Net.send("remove", "id", c.id()));
            y += 46;
        }
    }

    /** Freunde auswählen, für einen Gruppenanruf oder zum Dazuholen. */
    private static void pick() {
        boolean adding = Phone.inCall();
        title(adding ? "Dazuholen" : "Gruppenanruf", adding ? Page.CALL : Page.CALLS);
        List<Contact> people = friendList();
        people.removeIf(c -> Phone.members.stream().anyMatch(m -> m.id().equals(c.id())));
        int free = Proto.MAX_MEMBERS - 1 - Phone.members.size();
        double y = list(people.size() * 46 + 50);
        Shape old = g.getClip();
        g.clipRect(0, TOP + 44, W, BOTTOM - TOP - 94);
        if (people.isEmpty()) text("Keine weiteren Freunde.", L, y + 14, font(12, false), DIM);
        for (Contact c : people) {
            boolean on = Phone.picked.contains(c.id());
            avatar(c.id(), L + 16, y + 20, 16);
            text(fit(c.name(), 140, font(13, true)), L + 42, y + 18, font(13, true), TEXT);
            text(c.online() ? "online" : "offline", L + 42, y + 32, font(11, true), DIM);
            round(R - 22, y + 10, 20, 20, 5, on ? SUN : CARD);
            if (on) icon('h', R - 12, y + 20, 14, INK);
            hit(L, y, R - L, 44, () -> {
                if (!Phone.picked.remove(c.id()) && Phone.picked.size() < free) Phone.picked.add(c.id());
            });
            y += 46;
        }
        g.setClip(old);
        int n = Phone.picked.size();
        Color c = n == 0 ? CARD : GREEN;
        if (adding) {
            half("Hinzufügen (" + n + ")", L, R - L, c, () -> Phone.dial(List.copyOf(Phone.picked), Phone.video));
        } else {
            half("Anruf (" + n + ")", L, 109, c, () -> Phone.dial(List.copyOf(Phone.picked), false));
            half("Video (" + n + ")", L + 117, 109, c, () -> Phone.dial(List.copyOf(Phone.picked), true));
        }
    }

    private static void half(String label, int x, int w, Color c, Runnable r) {
        key(x, BOTTOM - 42, w, 34, 7, c);
        center(label, x + w / 2.0, BOTTOM - 20, font(13, true), on(c));
        hit(x, BOTTOM - 42, w, 34, r);
    }

    private static double bubbleHeight(Msg m) {
        return wrap(m.text(), 150, font(12, false)).size() * 15 + 12 + 16;
    }

    private static void bubble(Msg m, double y, double h) {
        boolean own = m.from().equals(Phone.me);
        List<String> lines = wrap(m.text(), 150, font(12, false));
        double w = 22;
        for (String l : lines) w = Math.max(w, g.getFontMetrics(font(12, false)).stringWidth(l) + 22);
        double x = own ? R - w : L;
        round(x, y, w, h, 8, own ? SUN : CARD);
        g.fill(new Rectangle2D.Double(own ? x + w - 8 : x, y + h - 8, 8, 8)); // eckige Ecke zeigt, wer spricht
        for (int i = 0; i < lines.size(); i++) text(lines.get(i), x + 11, y + 17 + i * 15, font(12, false), own ? INK : TEXT);
        if (own) right(when(m.time()), R - 4, y + h + 10, font(10, true), DIM);
        else text(when(m.time()), L + 4, y + h + 10, font(10, true), DIM);
    }

    private static void link() {
        title("Smartphone koppeln", null);
        int y = TOP + 80;
        for (String s : wrap("Öffne ademerci.github.io/ballersphone auf deinem Smartphone und gib diesen Code ein. Er gilt fünf Minuten und nur einmal.", R - L, font(12, false))) {
            text(s, L, y, font(12, false), DIM);
            y += 17;
        }
        round(L, y + 14, R - L, 62, 8, CARD);
        center(Phone.linkCode.isEmpty() ? "…" : Phone.linkCode.substring(0, 4) + " " + Phone.linkCode.substring(4), W / 2, y + 54, font(30, true), SUN);
        text("Gib den Code niemandem weiter.", L, y + 100, font(12, false), DIM);
        pill("Neuer Code", y + 122, SUN, () -> Phone.go(Page.LINK));
        pill("Alle Smartphones trennen", y + 164, new Color(0x6b2a4a), () -> Net.send("unlink"));
    }

    private static void pill(String label, double y, Color c, Runnable r) {
        key(L, y, R - L, 34, 7, c);
        center(label, W / 2, y + 22, font(13, true), on(c));
        hit(L, y, R - L, 34, r);
    }

    private static void call() {
        CallState s = Phone.call;
        boolean outgoingVideo = Phone.camera && s == CallState.OUTGOING, group = s == CallState.ACTIVE && Phone.group();
        Member one = Phone.members.isEmpty() ? null : Phone.members.getFirst();
        BufferedImage back = outgoingVideo ? PhoneCamera.preview : s == CallState.ACTIVE && !group ? Phone.frames.get(one.slot()) : null;
        for (int i = 0; i < 4; i++) { // Himmelsstreifen wie auf der Startseite, ohne Sonne
            g.setColor(new Color(SCENE[i][4]));
            g.fillRect(0, i == 0 ? 0 : 320 + i * 60, W, H);
        }
        if (group) {
            tiles();
        } else if (back != null) {
            cover(back, 0, 0, W, H, outgoingVideo && Phone.frontCamera);
        } else if (one != null) {
            int shown = Math.min(3, Phone.members.size());
            for (int i = 0; i < shown; i++) avatar(Phone.members.get(i).id(), W / 2.0 + (i - (shown - 1) / 2.0) * 70, 225, shown == 1 ? 48 : 30);
            if (s == CallState.ACTIVE && Phone.video && !one.camera()) center("Kamera ist aus", W / 2, 300, font(12, false), DIM);
        }
        if (back != null || group) {
            g.setPaint(new GradientPaint(0, 0, new Color(0, 0, 0, 150), 0, 130, new Color(0, true)));
            g.fillRect(0, 0, W, 130);
            g.setPaint(new GradientPaint(0, H - 190, new Color(0, true), 0, H, new Color(0, 0, 0, 190)));
            g.fillRect(0, H - 190, W, 190);
        }
        int size = group ? 15 : 21;
        center(fit(Phone.callTitle(), 210, font(size, true)), W / 2, group ? 72 : 82, font(size, true), Color.WHITE);
        long seconds = (System.currentTimeMillis() - Phone.since) / 1000;
        center(switch (s) {
            case OUTGOING -> "Klingelt …";
            case RINGING -> Phone.video ? "Eingehender Videoanruf" : "Eingehender Anruf";
            case ACTIVE -> clock(seconds) + (!group && one.muted() ? " · stummgeschaltet" : "");
            case ENDED -> switch (Phone.endReason) {
                case "busy" -> "Besetzt";
                case "offline" -> "Nicht erreichbar";
                case "declined" -> "Anruf abgelehnt";
                case "missed" -> "Keine Antwort";
                case "elsewhere" -> "Auf anderem Gerät angenommen";
                case "lost" -> "Verbindung getrennt";
                default -> "Anruf beendet";
            };
            case NONE -> "";
        }, W / 2, group ? 88 : 102, font(13, true), TEXT);

        if (s == CallState.RINGING) {
            button('p', W / 2.0 + 58, H - 105, 29, GREEN, INK, Phone::accept);
            button('e', W / 2.0 - 58, H - 105, 29, RED, Color.WHITE, Phone::hangup);
            center("Annehmen [" + BallersPhoneClient.ACCEPT.getTranslatedKeyMessage().getString() + "]", W / 2 + 58, H - 58, font(11, true), TEXT);
            center("Ablehnen [" + BallersPhoneClient.DECLINE.getTranslatedKeyMessage().getString() + "]", W / 2 - 58, H - 58, font(11, true), TEXT);
        } else if (s == CallState.ACTIVE || s == CallState.OUTGOING) {
            if (s == CallState.ACTIVE && !group && Phone.camera && PhoneCamera.preview != null) {
                Shape old = g.getClip();
                g.clip(new RoundRectangle2D.Double(R - 68, 116, 68, 110, 12, 12));
                cover(PhoneCamera.preview, R - 68, 116, 68, 110, Phone.frontCamera);
                g.setClip(old);
            }
            control(0, 0, Phone.muted ? 'M' : 'a', "Mikro", !Phone.muted, () -> {
                Phone.muted = !Phone.muted;
                Media.microphone();
                Phone.sendState();
            });
            control(1, 0, 'k', "Lautsprecher", Phone.speaker, () -> Phone.speaker = !Phone.speaker);
            control(2, 0, 'v', "Kamera", Phone.camera, () -> {
                Phone.camera = !Phone.camera;
                Phone.sendState();
            });
            control(3, 0, 'f', "Drehen", false, () -> Phone.frontCamera = !Phone.frontCamera);
            control(0, 1, 'm', "Nachricht", false, () -> {
                if (Phone.group() || !Phone.contacts.containsKey(one.id())) Phone.go(Page.CHATS);
                else Phone.chat(one.id());
            });
            control(1, 1, '+', "Dazuholen", false, () -> Phone.go(Page.PICK));
            button('e', cx(3), H - 85, 21, RED, Color.WHITE, Phone::hangup);
            center("Auflegen", cx(3), H - 53, font(10, true), TEXT);
        }
    }

    /** Kacheln für alle Teilnehmer, die eigene zuletzt. */
    private static void tiles() {
        int n = Phone.members.size() + 1, cols = n <= 2 ? 1 : 2, rows = (n + cols - 1) / cols;
        double top = 100, w = (W - 24.0 - (cols - 1) * 6) / cols, h = (H - 185 - top - (rows - 1) * 6) / rows;
        for (int i = 0; i < n; i++) {
            Member m = i < n - 1 ? Phone.members.get(i) : null;
            double x = 12 + i % cols * (w + 6), y = top + i / cols * (h + 6);
            BufferedImage img = m == null ? PhoneCamera.preview : Phone.frames.get(m.slot());
            Shape old = g.getClip();
            g.clip(new RoundRectangle2D.Double(x, y, w, h, 12, 12));
            round(x, y, w, h, 0, CARD);
            if (img != null) cover(img, x, y, w, h, m == null && Phone.frontCamera);
            else avatar(m == null ? Phone.me : m.id(), x + w / 2, y + h / 2 - 4, Math.min(24, h / 4));
            String label = m == null ? "Du" : m.ringing() ? m.name() + " · klingelt" : m.name();
            boolean muted = m == null ? Phone.muted : m.muted();
            Font f = font(10, true);
            label = fit(label, (int) w - (muted ? 34 : 20), f);
            round(x + 5, y + h - 19, g.getFontMetrics(f).stringWidth(label) + (muted ? 26 : 12), 14, 4, GLASS);
            text(label, x + 11, y + h - 9, f, Color.WHITE);
            if (muted) icon('M', x + 21 + g.getFontMetrics(f).stringWidth(label), y + h - 12, 10, Color.WHITE);
            g.setClip(old);
        }
    }

    private static int cx(int col) {
        return (int) (W / 2 + (col - 1.5) * 58);
    }

    private static void control(int col, int row, char icon, String label, boolean on, Runnable r) {
        int x = cx(col), y = H - 155 + row * 70;
        button(icon, x, y, 21, on ? TEXT : GLASS, on ? INK : Color.WHITE, r);
        center(label, x, y + 32, font(10, true), TEXT);
    }

    private static void recents() {
        wallpaper();
        g.setColor(GLASS);
        g.fillRect(0, 0, W, H);
        center("Letzte Apps", W / 2, 72, font(16, true), TEXT);
        if (RECENT.isEmpty()) center("Noch nichts geöffnet", W / 2, H / 2, font(12, false), DIM);
        List<Page> pages = new ArrayList<>(RECENT.keySet()).reversed();
        for (int i = 0; i < pages.size(); i++) {
            Page p = pages.get(i);
            int w = 94, h = w * H / W, x = i % 2 == 0 ? 30 : 146, y = 92 + i / 2 * (h + 14);
            g.drawImage(RECENT.get(p), x, y, w, h, null);
            hit(x, y, w, h, () -> Phone.go(p));
        }
    }

    private static void banner() {
        key(14, 36, W - 28, 50, 8, TEXT);
        text(fit(Phone.banner.title(), 200, font(13, true)), 28, 56, font(13, true), INK);
        text(fit(Phone.banner.text(), 210, font(12, false)), 28, 73, font(12, false), INK);
        String peer = Phone.banner.peer();
        hit(14, 36, W - 28, 50, () -> {
            Phone.banner = null;
            if (!peer.isEmpty()) Phone.chat(peer);
        });
    }

    // Bausteine

    private static List<Contact> friendList() {
        List<Contact> l = new ArrayList<>(Phone.contacts.values());
        l.removeIf(c -> !c.friend());
        l.sort(Comparator.comparing((Contact c) -> !c.online()).thenComparing(c -> c.name().toLowerCase(Locale.ROOT)));
        return l;
    }

    private static void title(String s, Page back) {
        int x = L;
        if (back != null) {
            g.setColor(SUN);
            g.setStroke(new BasicStroke(3f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            g.draw(new Line2D.Double(L + 8, TOP + 15, L + 1, TOP + 22));
            g.draw(new Line2D.Double(L + 1, TOP + 22, L + 8, TOP + 29));
            hit(L - 10, TOP + 6, 32, 34, () -> Phone.go(back));
            x += 20;
        }
        text(s, x, TOP + 29, font(19, true), TEXT);
    }

    /** Begrenzt das Scrollen, setzt den Ausschnitt und liefert die Startposition. */
    private static double list(double content) {
        int from = TOP + 44;
        Phone.scroll = Math.min(Phone.scroll, Math.max(0, content - (BOTTOM - from)));
        g.clipRect(0, from, W, BOTTOM - from);
        return from - Phone.scroll;
    }

    private static void hit(double x, double y, double w, double h, Runnable r) {
        Rectangle clip = g.getClipBounds();
        double top = Math.max(y, clip.y), bottom = Math.min(y + h, clip.y + clip.height);
        if (bottom > top) HITS.add(new Hit(x, top, w, bottom - top, r));
    }

    private static void button(char icon, double x, double y, double r, Color back, Color fore, Runnable action) {
        key(x - r, y - r, 2 * r, 2 * r, r * 0.36, back);
        icon(icon, x, y, r * 1.05, fore);
        hit(x - r - 3, y - r - 3, 2 * r + 6, 2 * r + 6, action);
    }

    private static void avatar(String id, double x, double y, double r) {
        BufferedImage face = Faces.get(id);
        if (face != null) {
            Object old = g.getRenderingHint(RenderingHints.KEY_INTERPOLATION);
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR);
            Shape clip = g.getClip();
            g.clip(new RoundRectangle2D.Double(x - r, y - r, 2 * r, 2 * r, r * 0.6, r * 0.6));
            g.drawImage(face, (int) (x - r), (int) (y - r), (int) (2 * r), (int) (2 * r), null);
            g.setClip(clip);
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, old);
            return;
        }
        round(x - r, y - r, 2 * r, 2 * r, r * 0.3, Color.getHSBColor((id.hashCode() & 0xff) / 255f, 0.45f, 0.62f));
        String n = id.equals(Phone.me) ? "Du" : Phone.members.stream().filter(m -> m.id().equals(id)).map(Member::name).findFirst().orElseGet(() -> Phone.name(id));
        center(n.substring(0, 1).toUpperCase(Locale.ROOT), x, y + r * 0.36, font((int) r, true), Color.WHITE);
    }

    /** Füllt die Fläche mit dem Bild und schneidet den Überstand ab. */
    private static void cover(BufferedImage img, double x, double y, double w, double h, boolean mirror) {
        double s = Math.max(w / img.getWidth(), h / img.getHeight()), iw = img.getWidth() * s, ih = img.getHeight() * s;
        AffineTransform t = AffineTransform.getTranslateInstance(x + (w - iw) / 2 + (mirror ? iw : 0), y + (h - ih) / 2);
        t.scale(mirror ? -s : s, s);
        g.drawImage(img, t, null);
    }

    private static void icon(char c, double x, double y, double size, Color color) {
        AffineTransform old = g.getTransform();
        g.translate(x, y);
        g.scale(size / 24, size / 24);
        g.setColor(color);
        g.setStroke(new BasicStroke(2.4f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        switch (c) {
            case 'p', 'e' -> {
                g.rotate(c == 'p' ? Math.toRadians(-135) : 0);
                g.setStroke(new BasicStroke(5f, BasicStroke.CAP_BUTT, BasicStroke.JOIN_ROUND));
                g.draw(new Arc2D.Double(-10, -4, 20, 16, 20, 140, Arc2D.OPEN));
                g.fill(new RoundRectangle2D.Double(-12, -1, 7, 7, 3, 3));
                g.fill(new RoundRectangle2D.Double(5, -1, 7, 7, 3, 3));
            }
            case 'v' -> {
                g.fill(new RoundRectangle2D.Double(-11, -7, 15, 14, 5, 5));
                g.fill(poly(6, -2, 12, -6, 12, 6, 6, 2));
            }
            case 'm' -> {
                g.fill(new RoundRectangle2D.Double(-11, -10, 22, 16, 9, 9));
                g.fill(poly(-7, 4, -7, 11, 1, 4));
            }
            case 'l' -> {
                g.draw(new RoundRectangle2D.Double(-6, -11, 12, 22, 5, 5));
                g.draw(new Line2D.Double(-1, 7, 1, 7));
            }
            case 'H' -> {
                Path2D p = new Path2D.Double();
                p.moveTo(0, 10);
                p.curveTo(-18, -2, -10, -13, 0, -5);
                p.curveTo(10, -13, 18, -2, 0, 10);
                g.fill(p);
            }
            case 'P' -> g.fill(poly(-6, -9, 10, 0, -6, 9));
            case 'r' -> {
                g.draw(new RoundRectangle2D.Double(-10, -11, 20, 22, 7, 7));
                g.fill(poly(-3, -5, 6, 0, -3, 5));
            }
            case '+' -> {
                g.draw(new Line2D.Double(-8, 0, 8, 0));
                g.draw(new Line2D.Double(0, -8, 0, 8));
            }
            case 'x' -> {
                g.draw(new Line2D.Double(-6, -6, 6, 6));
                g.draw(new Line2D.Double(-6, 6, 6, -6));
            }
            case 'h' -> {
                g.draw(new Line2D.Double(-7, 0, -2, 6));
                g.draw(new Line2D.Double(-2, 6, 8, -6));
            }
            case 'u', 'g' -> {
                double dx = c == 'g' ? -4 : 0;
                g.fill(new Ellipse2D.Double(-5 + dx, -10, 10, 10));
                g.fill(new Arc2D.Double(-9 + dx, 2, 18, 18, 0, 180, Arc2D.PIE));
                if (c == 'g') {
                    g.fill(new Ellipse2D.Double(3, -7, 8, 8));
                    g.fill(new Arc2D.Double(5, 3, 9, 15, 0, 180, Arc2D.PIE));
                }
            }
            case 's' -> g.fill(poly(-9, -9, 11, 0, -9, 9, -5, 0));
            case 'f' -> {
                g.draw(new Arc2D.Double(-8, -8, 16, 16, 30, 130, Arc2D.OPEN));
                g.draw(new Arc2D.Double(-8, -8, 16, 16, 210, 130, Arc2D.OPEN));
                g.fill(poly(3, -4, 11, -4, 9, -11));
                g.fill(poly(-3, 4, -11, 4, -9, 11));
            }
            case 'k' -> {
                g.fill(poly(-10, -4, -5, -4, 1, -9, 1, 9, -5, 4, -10, 4));
                g.draw(new Arc2D.Double(-3, -5, 10, 10, -50, 100, Arc2D.OPEN));
                g.draw(new Arc2D.Double(-6, -9, 18, 18, -50, 100, Arc2D.OPEN));
            }
            case 'a', 'M' -> {
                g.fill(new RoundRectangle2D.Double(-4, -11, 8, 14, 8, 8));
                g.draw(new Arc2D.Double(-8, -9, 16, 16, 180, 180, Arc2D.OPEN));
                g.draw(new Line2D.Double(0, 7, 0, 11));
                if (c == 'M') g.draw(new Line2D.Double(-10, -10, 10, 10));
            }
            default -> throw new IllegalArgumentException("Symbol " + c);
        }
        g.setTransform(old);
    }

    private static Shape poly(double... p) {
        Path2D s = new Path2D.Double();
        s.moveTo(p[0], p[1]);
        for (int i = 2; i < p.length; i += 2) s.lineTo(p[i], p[i + 1]);
        s.closePath();
        return s;
    }

    /** Taste wie ein Block: Fläche mit dunkler Kante unten. */
    private static void key(double x, double y, double w, double h, double r, Color c) {
        round(x, y + 2, w, h, r, new Color(c.getRed() * 5 / 8, c.getGreen() * 5 / 8, c.getBlue() * 5 / 8, c.getAlpha()));
        round(x, y, w, h, r, c);
    }

    /** Schriftfarbe auf einer Taste: dunkel auf hellen Farben. */
    private static Color on(Color c) {
        return c == CARD ? DIM : c == SUN || c == GREEN || c == TEXT ? INK : TEXT;
    }

    private static void presence(double x, double y, boolean online) {
        round(x - 6, y - 6, 12, 12, 3, BG);
        round(x - 4, y - 4, 8, 8, 2, online ? GREEN : OFF);
    }

    private static void round(double x, double y, double w, double h, double r, Color c) {
        g.setColor(c);
        g.fill(new RoundRectangle2D.Double(x, y, w, h, 2 * r, 2 * r));
    }

    private static void circle(double x, double y, double r, Color c) {
        g.setColor(c);
        g.fill(new Ellipse2D.Double(x - r, y - r, 2 * r, 2 * r));
    }

    private static final Map<Integer, Font> FONTS = new HashMap<>();

    // Dieselbe Reihenfolge wie font-family in docs/style.css: DIN-artige Schrift des Systems, sonst die Standardschrift.
    private static final String FAMILY = java.util.stream.Stream.of("Bahnschrift", "DIN Alternate", "Avenir Next", "DejaVu Sans")
            .filter(Set.of(GraphicsEnvironment.getLocalGraphicsEnvironment().getAvailableFontFamilyNames())::contains)
            .findFirst().orElse(Font.SANS_SERIF);

    private static Font font(int size, boolean bold) {
        return FONTS.computeIfAbsent(bold ? -size : size, k -> new Font(FAMILY, bold ? Font.BOLD : Font.PLAIN, size));
    }

    private static void text(String s, double x, double y, Font f, Color c) {
        g.setFont(f);
        g.setColor(c);
        g.drawString(s, (float) x, (float) y);
    }

    private static void center(String s, double x, double y, Font f, Color c) {
        text(s, x - g.getFontMetrics(f).stringWidth(s) / 2.0, y, f, c);
    }

    private static void right(String s, double x, double y, Font f, Color c) {
        text(s, x - g.getFontMetrics(f).stringWidth(s), y, f, c);
    }

    private static String fit(String s, int width, Font f) {
        FontMetrics m = g.getFontMetrics(f);
        if (m.stringWidth(s) <= width) return s;
        int n = s.length();
        while (n > 0 && m.stringWidth(s.substring(0, n) + "…") > width) n--;
        return s.substring(0, n) + "…";
    }

    private static List<String> wrap(String s, int width, Font f) {
        FontMetrics m = g.getFontMetrics(f);
        List<String> out = new ArrayList<>();
        int start = 0;
        while (start < s.length()) {
            int end = start + 1, space = -1;
            while (end <= s.length() && m.stringWidth(s.substring(start, end)) <= width) {
                if (s.charAt(end - 1) == ' ') space = end;
                end++;
            }
            end = end > s.length() ? s.length() : space > 0 ? space : Math.max(start + 1, end - 1);
            out.add(s.substring(start, end));
            start = end;
        }
        return out;
    }

    private static String clock(long s) {
        return s >= 3600 ? String.format("%d:%02d:%02d", s / 3600, s / 60 % 60, s % 60) : String.format("%d:%02d", s / 60, s % 60);
    }

    private static String when(long ms) {
        ZonedDateTime t = Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault());
        return (t.toLocalDate().equals(LocalDate.now()) ? TIME : DAY).format(t);
    }
}
