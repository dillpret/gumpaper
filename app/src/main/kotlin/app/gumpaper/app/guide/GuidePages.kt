package app.gumpaper.app.guide

import app.gumpaper.app.ui.IconDrawable.Icon
import app.gumpaper.app.bag.MakeIcon
import app.gumpaper.core.model.ToolType
import app.gumpaper.store.StarterBag

/**
 * What the help guide says (SCOPE-12, WU-34). Every picture is a real screen, taken by
 * GuidePicturesTest; [Point.mark] names the control it points at, and the place of that control is
 * written down when the picture is taken, so a control that moves takes its number with it. To
 * refresh every picture after a screen has changed: `./gradlew :app:refreshGuidePictures`.
 *
 * Sides are never named ("on the left"), because left-handed use swaps them (CTRL-02).
 */
object GuidePages {
    /** One numbered line under a picture. */
    class Point(val mark: String, val name: String, val text: String)

    /**
     * A picture with its words. With [points] it is a labelled drawing; without, a step with a
     * [caption]. [touch] names the mark where a finger or pen goes, shown as a ring.
     */
    class Panel(val picture: String, val caption: String = "", val points: List<Point> = emptyList(), val touch: String? = null)

    sealed interface Sign
    class Drawn(val icon: Icon) : Sign
    class Thing(val what: MakeIcon.What) : Sign

    class Word(val word: String, val sign: Sign, val meaning: String)

    /** [steps]: the panels are read in order and numbered; otherwise each is a labelled drawing. */
    class Page(val key: String, val tab: String, val title: String, val intro: String, val panels: List<Panel> = emptyList(), val steps: Boolean = false, val words: List<Word> = emptyList())

    val all: List<Page> = listOf(
        Page("top", "Along the top", "What the things along the top do",
            "Everything you need while reading hangs from the top edge. Your bag is in one corner and the buttons are in the other.",
            listOf(
                Panel("top-bag", points = listOf(
                    Point("buckle", "The buckle", "Opens your bag. Your Bibles, notebooks, every pen and the settings are inside."),
                    Point("loops", "Quick slots", "The tools you use most. Tap one to take it in hand. A pouch, pen roll or sticker book here opens under the bag when you tap it."),
                    Point("eraser", "The eraser", "Rubs out only what it touches. Tap it again while you hold it to change its size."),
                    Point("hand", "The tool in your hand", "It hangs lower than the others. One that has no quick slot of its own hangs here at the end."),
                )),
                Panel("top-page", points = listOf(
                    Point("reference", "Where you are", "Tap it to go to another book or chapter. The arrows beside it go one chapter back or on."),
                    Point("new-note", "New note", "Starts a note about the words you mark next. The dot is the colour the note will have."),
                    Point("passage", "Place a passage", "Lays verses from another part of your Bible on the page, as a clipping."),
                    Point("picture", "Add a picture", "Lays a photo or picture from your tablet on the page, or in the note you are writing."),
                    Point("undo", "Undo and redo", "Takes back the last thing you did, or brings it back."),
                    Point("help", "This guide", "It is always here, and in the bag workshop too."),
                    Point("margin", "The margin's handle", "Tap it, or drag it across the page, to open the magic margin. Your notes are in there."),
                )),
                Panel("top-notebook", caption = "In a notebook, one button is different:", points = listOf(
                    Point("paste", "Paste", "Takes the place of New note. It lays text or a picture you copied in another app on the page."),
                )),
            )),
        Page("notes", "Notes", "Write a note about a verse",
            "You can write anywhere on the Bible's own paper with any pen. When a thought needs more room, make a note. It lives in the magic margin, tied to the words it is about. Writing needs a stylus, and a finger moves the page.",
            listOf(
                Panel("note-1", "Tap New note. It lights up while it waits.", touch = "new-note"),
                Panel("note-2", "Underline or circle the words with any pen. That mark starts the note.", touch = "words"),
                Panel("note-3", "The magic margin opens with a copy of those words. Write next to it, for as long as you like."),
                Panel("note-4", "The note leaves a flag beside the verse. Tap the flag whenever you want to go back to the note.", touch = "flag"),
            ), steps = true),
        Page("references", "Cross references", "Find verses about the same thing",
            "Your Bible knows which verses belong together. This works without the internet.",
            listOf(
                Panel("reference-1", "Hold a finger on a verse for a moment, until a slip of paper slides out.", touch = "verse"),
                Panel("reference-2", "Tap a line to read that passage. Android's Back brings you back to where you were.", touch = "row"),
                Panel("reference-3", "Or tap the button at the end of a line to take the verses with you. Then tap the paper where you want them.", touch = "clip"),
            ), steps = true),
        Page("clippings", "Clippings", "Put verses in a notebook",
            "A clipping is a piece of your Bible, cut out and laid on another page. Open a notebook from your bag first.",
            listOf(
                Panel("clipping-1", "Tap Place a passage.", touch = "passage"),
                Panel("clipping-2", "Choose the book and the chapter, then slide from the first verse to the last. One verse is two taps on it.", touch = "verses"),
                Panel("clipping-3", "The verses lie down under your writing. Hold and drag to move them, or drag the edge to make them wider. Then tap Done.", touch = "done"),
                Panel("clipping-4", "Now you can write on them like any other paper. Hold a finger on a clipping to see what else it can do."),
            ), steps = true),
        Page("bag", "Your bag", "What is in your bag",
            "Tap the buckle to open the bag, and tap anything to use it. Nothing in here can be moved or lost by accident. Tap the page beside the bag to close it.",
            listOf(Panel("bag", points = listOf(
                Point("tabs", "Tabs", "Each tab turns to another divider: Bibles, notebooks, pens, highlighters, tape and stickers."),
                Point("tool", "A tool", "Tap it to take it in hand. The bag closes so you can write."),
                Point("roll", "A pen roll", "Tap it to open it. Pouches, tape rings and sticker books open the same way."),
                Point("loops", "Quick slots", "What hangs in these loops stays in reach while you read."),
                Point("edit", "Edit bag", "Opens the bag workshop, where you make, change and move things."),
                Point("settings", "Settings", "Light or dark buttons, your writing hand, where clippings sit in the margin, and backups."),
            )))),
        Page("workshop", "Bag workshop", "Change what is in your bag",
            "Tap Edit bag to get here. Drag things where you want them, or tap one to see what you can do with it: change its colour, size and shine (you can always mix a colour of your own), copy it, put it in a quick slot or name it. Pouches, pen rolls, sticker books, tape rings and type cases go in quick slots too.",
            listOf(Panel("workshop", points = listOf(
                Point("make", "Make new", "Makes a pen, a roll of tape, a pouch, a notebook, another Bible and much more."),
                Point("decorate", "Decorate", "Write, tape and stick on the bag itself, its pockets and your book covers. Tap it again to stop."),
                Point("buckle", "The buckle", "Here it changes what your bag is made of, and its colour and name."),
                Point("add-tab", "Add a divider", "Makes room for more, with a tab of its own."),
                Point("basket", "Wastebasket", "Drag things here to throw them away. Tap it to take them out again."),
                Point("done", "Done", "Goes back to the open bag."),
            )))),
        Page("books", "New books", "Make a notebook or another Bible",
            "You choose the paper, the lines and the cover, and then the book is bound.",
            listOf(
                Panel("book-1", "In the bag workshop, tap Make new. Then tap Notebook or Bible.", touch = "notebook"),
                Panel("book-2", "Choose how it looks. In a Bible, take your time over the text, because it stays as it is once the book is bound. The rest can be changed later.", touch = "bind"),
                Panel("book-3", "Write a name on the cover, or leave it for later with Not now. The book is waiting in your bag."),
            ), steps = true),
        Page("words", "What words mean", "What GumPaper's words mean",
            "Some things here have names of their own.",
            words = listOf(
                Word("Magic margin", Drawn(Icon.NOTE), "The strip of paper beside your Bible where notes are written. It opens from the page's edge, and grows as you write."),
                Word("Clipping", Drawn(Icon.CLIP), "Verses or copied text cut out as a piece of paper. You can move it, tape it down and write on it."),
                Word("Cross reference", Drawn(Icon.XREF), "Another verse about the same thing. Hold a finger on a verse to see them."),
                Word("Bind", Thing(MakeIcon.Bible), "To finish making a book. The text of a Bible never moves after that, so your writing always stays beside the right words. For other colours, margins or pages, hold a finger on the book in your bag and tap Change this Bible or Change this notebook."),
                Word("Heading stencil", Thing(MakeIcon.Tool(ToolType.HEADING)), "For titles in a notebook. Draw a box with it and write the title inside. Your titles become the list of contents at the front."),
                Word("Tweezers", Thing(MakeIcon.Tool(ToolType.TWEEZERS)), "Lets your stylus pick up and move clippings, photos and stickers, as holding a finger on them does."),
                Word("Ruler", Thing(MakeIcon.Tool(ToolType.RULER)), "Keeps lines straight. Tap it in your bag to bring it out, slide it with a finger, and turn it with two. While it is out, whatever you draw with runs along it. Tap it in the bag again to put it away."),
                Word("Wax pencil", Thing(MakeIcon.Tool(ToolType.WAX)), "A soft, crayon-like highlighter with a rough edge. Printed words stay readable through it."),
                Word("Quick slots", Drawn(Icon.SATCHEL), "The loops on the bag's flap. Tools and whole pouches in them can be reached without opening the bag."),
                Word("Divider", Drawn(Icon.LABEL), "One of the stiff pages inside your bag. Each has a tab at the top."),
                Word("Loop", Thing(MakeIcon.Loop), "An elastic band on a divider that holds one tool."),
                Word("Pocket", Thing(MakeIcon.Pocket), "A flat place on a divider to slip a few things into. Tap it to raise them and see their tips."),
                Word("Pouch", Thing(MakeIcon.Pouch), "A small bag inside your bag. Tap it to open it."),
                Word("Pen roll", Thing(MakeIcon.PenRoll), "A wrap that holds a set of pens. Tap it to unroll it."),
                Word("Type case", Thing(MakeIcon.TypeCase), "Keeps your lettering styles, for typing words onto a page or a cover."),
                Word("Paper pad", Thing(MakeIcon.Piece(ToolType.SCRAP, StarterBag.PAPERS)), "Loose pieces of paper to lay on a page and write on."),
                Word("Name tape", Drawn(Icon.EDIT), "A strip wrapped round a pen or pencil, with a name you write on it yourself."),
                Word("Keepsake", Drawn(Icon.KEEPSAKE), "A pen, tape or sticker you keep for one subject, such as prayer. Everything you mark with it is gathered in its own pocket. Put it beside a title or a few lines, and the picture shows them whole."),
                Word("Wastebasket", Drawn(Icon.THROW_AWAY), "Where thrown-away things wait until you empty it. You can put them back."),
            )),
    )

    /** Every picture the guide shows, with the marks it needs. */
    val pictures: Map<String, Set<String>> = all.flatMap { it.panels }.associate { p -> p.picture to (p.points.map { it.mark } + listOfNotNull(p.touch)).toSet() }
}
