package com.example.moogle.service;

import com.example.moogle.model.WebPage;
import javax.swing.text.MutableAttributeSet;
import javax.swing.text.html.*;
import javax.swing.text.html.parser.ParserDelegator;
import java.io.*;
import java.net.URI;
import java.util.*;
import java.util.regex.Pattern;

final class CrawlHtml extends HTMLEditorKit.ParserCallback {
    private final URI url;
    private URI base;
    private boolean hasBase, inTitle, inBody, linked, tooDeep;
    private final StringBuilder title = new StringBuilder();
    private final ArrayList<String> links = new ArrayList<>();

    private static final Pattern NOISE = Pattern.compile(
            "noscript|template|nav|navigation|footer|aside|complementary|sidebar|ad|ads|advertisement|ad-slot|sponsored"
            + "|related(?:-content|-posts|-articles|-songs)?|recommendations?|recommended(?:-articles|-posts)?"
            + "|cookie(?:s|-banner|-consent|-notice)?|login|sign-in|signup|register|share|social-share|hidden");
    private static final Pattern HIDDEN = Pattern.compile(
            "(?:^|;)\\s*(?:display\\s*:\\s*none|visibility\\s*:\\s*hidden)\\b", Pattern.CASE_INSENSITIVE);
    private final Block body = new Block(false, false);
    private final Deque<Block> stack = new ArrayDeque<>(List.of(body));
    private final List<Block> candidates = new ArrayList<>();
    private final StringBuilder line = new StringBuilder();

    // A nested article owns its text exclusively, so its parent cannot pool several cards.
    private static final class Block {
        final boolean main, hidden;
        Block next, lastChild;
        final Set<String> lines = new LinkedHashSet<>();
        int length, links;
        boolean continuation;

        Block(boolean main, boolean hidden) {
            this.main = main;
            this.hidden = hidden;
        }

        double quality() {
            double prose = length - links;
            // Reward consecutive paragraphs, discount link-heavy lists even when long.
            return (prose + 15 * Math.min(4, lines.size())) * prose / Math.max(1, length);
        }
    }

    private void finishLine() {
        String text = line.toString().strip();
        line.setLength(0);
        if (text.isEmpty()) return;
        for (Block block : stack) {
            block.lines.add(text);
            if (block.main) break;
        }
        body.lines.add(text);
    }

    private String content() {
        finishLine();
        Block best = body;
        double bestQuality = -1;
        for (Block candidate : candidates) {
            double quality = candidate.quality();
            if (candidate.length > 0 && quality > bestQuality) {
                best = candidate;
                bestQuality = quality;
            }
        }
        var result = new LinkedHashSet<>(best.lines);
        if (best != body && best.length < 120 && best.lines.size() <= 2) {
            Block next = best.next;
            if (next != null && !next.main && next.quality() > 0
                    && (next.lines.size() >= 2 || next.length >= 40 || next.continuation)) {
                result.addAll(next.lines);
            }
        }
        if (result.size() > 1 && result.iterator().next().equalsIgnoreCase(title.toString().strip())) {
            result.remove(result.iterator().next());
        }
        return String.join("\n", result);
    }

    private CrawlHtml(URI url) { this.url = url; this.base = url; }

    static WebPage parse(URI url, String html) throws IOException {
        var parser = new CrawlHtml(url);
        // ParserDelegator's HTML 3.2 grammar otherwise treats body style elements as text.
        String visible = html.replaceAll("(?is)<(style|script)\\b[^>]*>.*?(?:</\\1\\s*>|\\z)", " ");
        // Map HTML5 containers to balanced HTML 3.2 callbacks, including fragment roots.
        visible = visible.replaceAll("(?is)<!--.*?-->", " ")
                .replaceAll("(?i)<(main|article|section|nav|footer|aside|header|noscript|template)(?=[\\s>])",
                        "<div data-section='$1'")
                .replaceAll("(?i)</(?:main|article|section|nav|footer|aside|header|noscript|template)\\s*>", "</div>");
        new ParserDelegator().parse(new StringReader(visible), parser, true);
        String content = parser.content();
        if (parser.tooDeep || content.isBlank()) throw new CrawlFailure(CrawlFailure.Reason.FETCH_FAILED);
        return new WebPage(url.toString(), parser.title.toString().strip(), content, parser.links);
    }

    @Override
    public void handleStartTag(HTML.Tag tag, MutableAttributeSet attrs, int pos) {
        // Bound ancestor walks on deeply nested, untrusted HTML.
        if (stack.size() >= 256) {
            tooDeep = true;
            return;
        }
        if (tag == HTML.Tag.TITLE) inTitle = true;
        if (tag == HTML.Tag.BODY) inBody = true;
        if (tag == HTML.Tag.A) linked = true;
        if (tag.isBlock() || tag == HTML.Tag.FORM) finishLine();
        String section = attribute(attrs, "data-section");
        String role = attribute(attrs, "role");
        String tokens = section + " " + role + " " + attribute(attrs, HTML.Attribute.CLASS)
                + " " + attribute(attrs, HTML.Attribute.ID);
        boolean hidden = stack.peek().hidden || tag == HTML.Tag.FORM
                || attrs.isDefined("hidden") || attribute(attrs, "aria-hidden").equals("true")
                || HIDDEN.matcher(attribute(attrs, HTML.Attribute.STYLE)).find()
                || Arrays.stream(tokens.split("\\s+")).anyMatch(t -> NOISE.matcher(t).matches());
        boolean main = section.equals("main") || section.equals("article") || role.equals("main");
        Block parent = stack.peek();
        Block block = new Block(main, hidden);
        if (!hidden && (tag.isBlock() || main)) {
            if (parent.lastChild != null) parent.lastChild.next = block;
            parent.lastChild = block;
            block.continuation = tokens.matches(".*\\b(?:article-body|post-content|lyrics|story-body|content)\\b.*");
            if (main) candidates.add(block);
        }
        stack.push(block);
        Object href = attrs.getAttribute(HTML.Attribute.HREF);
        if (tag == HTML.Tag.A && href != null) {
            URI link = CrawlUrls.resolve(base, href.toString().trim());
            if (link != null) links.add(link.toString());
        }
    }

    @Override
    public void handleSimpleTag(HTML.Tag tag, MutableAttributeSet attrs, int pos) {
        if (tag == HTML.Tag.BR) finishLine();
        if (tag == HTML.Tag.BASE && !hasBase && attrs.getAttribute(HTML.Attribute.HREF) instanceof String href) {
            URI next = CrawlUrls.resolve(url, href.trim());
            if (next != null) { base = next; hasBase = true; }
        }
    }

    @Override
    public void handleEndTag(HTML.Tag tag, int pos) {
        if (tag == HTML.Tag.TITLE) inTitle = false;
        if (tag == HTML.Tag.BODY) inBody = false;
        if (tag == HTML.Tag.A) linked = false;
        if (tag.isBlock() || tag == HTML.Tag.FORM) finishLine();
        if (stack.size() > 1) stack.pop();
    }

    private static String attribute(MutableAttributeSet attrs, Object key) {
        return Objects.toString(attrs.getAttribute(key), "").toLowerCase(Locale.ROOT);
    }

    @Override
    public void handleText(char[] text, int pos) {
        Block current = stack.peek();
        if (current.hidden) return;
        String value = new String(text).replaceAll("(?U)\\s+", " ").strip();
        if (inTitle) title.append(value).append(' ');
        else if (inBody && !value.isEmpty()) {
            line.append(value).append(' ');
            for (Block block : stack) {
                block.length += value.length();
                if (linked) block.links += value.length();
                if (block.main) break;
            }
        }
    }
}
