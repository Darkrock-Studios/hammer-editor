package com.darkrockstudios.apps.hammer.common.data.export

import com.darkrockstudios.apps.hammer.base.http.projectdata.ProjectData
import com.darkrockstudios.apps.hammer.base.image.ImageFormat
import com.darkrockstudios.apps.hammer.base.http.projectdata.ProjectTheme
import com.darkrockstudios.apps.hammer.common.data.ExportFont
import com.darkrockstudios.apps.hammer.common.data.ExportOptions
import io.documentnode.epub4kmp.domain.*
import io.documentnode.epub4kmp.epub.EpubWriter
import kotlinx.html.*
import kotlinx.html.stream.appendHTML
import okio.BufferedSink
import com.darkrockstudios.apps.hammer.base.markdown.ProseHtml
import com.darkrockstudios.apps.hammer.common.data.references.ImageLayout
import com.darkrockstudios.apps.hammer.common.data.references.ImageReferenceSyntax
import org.intellij.markdown.MarkdownElementTypes
import org.intellij.markdown.ast.ASTNode
import org.intellij.markdown.flavours.gfm.GFMFlavourDescriptor
import org.intellij.markdown.html.HtmlGenerator
import org.intellij.markdown.html.ImageGeneratingProvider
import org.intellij.markdown.parser.LinkMap

private data class TocEntry(val title: String, val href: String)

/** An image packaged in the book; [href] is relative to the chapter files. */
private class PackagedImage(val name: String, val href: String, val resource: Resource)

fun writeStoryAsEpub(
	sink: BufferedSink,
	projectName: String,
	projectData: ProjectData,
	chapters: List<StoryChapter>,
	language: String,
	strings: ExportStrings,
	options: ExportOptions = ExportOptions(),
	images: Map<Int, ExportImage> = emptyMap(),
	imageNames: Map<Int, String> = emptyMap(),
) {
	val authorName = projectData.authorName?.takeIf { it.isNotBlank() }
	val packagedImages = images.values.mapNotNull { image -> packageImage(image)?.let { image.id to it } }.toMap()

	val book = Book().apply {
		metadata.addTitle(projectName)
		authorName?.let { metadata.addAuthor(parseAuthor(it)) }
		metadata.language = language

		addStylesheet(buildStylesheet(projectData.theme, options.font))

		packagedImages.values.forEach { addResource(it.resource) }
		projectData.coverImageId?.let(packagedImages::get)?.let { coverImage = it.resource }

		// The cover page leads the spine but stays out of the table of contents.
		exportCover(projectData, images) { image ->
			val packaged = packagedImages[image.id] ?: return@exportCover null
			exportRaster(image)?.let { coverPageResource(projectName, packaged, it) }
		}?.let { page ->
			coverPage = page
			spine.addResource(page)
		}

		val effective = chapters.ifEmpty { listOf(StoryChapter(projectName, "")) }
		val tocEntries = effective.mapIndexed { index, chapter ->
			TocEntry(title = chapterTitle(index, chapter, options.numberChapters), href = "ch${index + 1}.xhtml")
		}

		// Title page, contents page, then the chapters.
		addSection(
			projectName,
			buildXhtmlResource(
				id = "title",
				href = "title.xhtml",
				title = projectName,
				bodyBuilder = { titlePageBody(projectName, authorName) },
			),
		)

		addSection(
			strings.contentsTitle,
			buildXhtmlResource(
				id = "toc",
				href = "toc.xhtml",
				title = strings.contentsTitle,
				bodyBuilder = { tocPageBody(strings.contentsTitle, tocEntries) },
			),
		)

		effective.forEachIndexed { index, chapter ->
			val entry = tocEntries[index]
			addSection(
				chapter.name,
				buildXhtmlResource(
					id = "ch${index + 1}",
					href = entry.href,
					title = chapter.name,
					bodyBuilder = {
						chapterBody(entry.title, chapter.markdown, options.keepBlankLines, packagedImages, imageNames)
					},
				),
			)
		}
	}

	EpubWriter().write(book, sink)
}

/**
 * Built from [Stylesheets.defaultReader] (serif type, first-line indents, h1 page break per chapter)
 * plus theme overlays — primary on h1 and links, secondary on h2, and a primary-colored title-page rule —
 * so the exported book inherits the project's chosen accent colors.
 */
private fun buildStylesheet(theme: ProjectTheme?, font: ExportFont): Stylesheet = stylesheet {
	raw(Stylesheets.defaultReader().css)
	raw("body { font-family: ${font.cssFamily}; }")

	// Title page presentation — applies even without a theme.
	raw(
		"""
		/* Each authored line is its own paragraph, so the indent has to be the only separator */
		p { margin: 0; }
		body.title-page { text-align: center; margin: 0; }
		.title-page-inner { margin-top: 30%; padding: 0 2em; }
		h1.book-title { font-size: 2.5em; margin: 0 0 0.4em 0; page-break-before: auto; }
		hr.title-rule { border: none; border-top: 2px solid currentColor; width: 40%; margin: 1em auto; }
		p.book-author { font-size: 1.2em; font-style: italic; margin: 0.5em 0; }
		body.toc-page h1.toc-title { text-align: center; margin-bottom: 1.5em; }
		h1.chapter-title { page-break-before: auto; }
		div.toc ol.toc-list { list-style: none; padding: 0; margin: 0; }
		div.toc li.toc-item { margin: 0.6em 0; text-indent: 0; }
		div.toc li.toc-item a { text-decoration: none; }
		.user-del { text-decoration: line-through; }
		img { display: block; max-width: 100%; height: auto; margin: 1em auto; }
		.align-left { text-align: left; }
		.align-center { text-align: center; }
		.align-right { text-align: right; }
		.align-justify { text-align: justify; }
		""".trimIndent(),
	)

	val primary = theme?.primary?.let(::argbHexToCssHex)
	val secondary = theme?.secondary?.let(::argbHexToCssHex)

	if (primary != null) {
		heading(1) { color(primary) }
		link { color(primary) }
		selector("hr.title-rule") { property("border-top", "2px solid $primary") }
	}
	if (secondary != null) {
		heading(2) { color(secondary) }
	}
}

/**
 * Project themes store colors as 8-digit ARGB hex (`#FFRRGGBB`); CSS wants 6-digit RGB.
 * Strip the alpha byte and uppercase. Returns null for anything we don't recognise so callers
 * can simply skip the override.
 */
internal fun argbHexToCssHex(argb: String): String? {
	val hex = argb.trim().removePrefix("#")
	return when (hex.length) {
		6 -> if (hex.all { it.isHexDigit() }) "#${hex.uppercase()}" else null
		8 -> if (hex.all { it.isHexDigit() }) "#${hex.substring(2).uppercase()}" else null
		else -> null
	}
}

private fun Char.isHexDigit(): Boolean = this in '0'..'9' || this in 'a'..'f' || this in 'A'..'F'

/** The DOCTYPE an EPUB 2 (OPS 2.0.1) content document declares; Apple Books rejects pages without it. */
private const val XHTML11_DOCTYPE =
	"<!DOCTYPE html PUBLIC \"-//W3C//DTD XHTML 1.1//EN\" \"http://www.w3.org/TR/xhtml11/DTD/xhtml11.dtd\">"

private fun buildXhtmlResource(
	id: String,
	href: String,
	title: String,
	css: String? = null,
	bodyBuilder: BODY.() -> Unit,
): Resource {
	val xhtml = buildString {
		append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
		append(XHTML11_DOCTYPE).append('\n')
		appendHTML(xhtmlCompatible = true).html(namespace = "http://www.w3.org/1999/xhtml") {
			head {
				title { +title }
				css?.let { style(type = "text/css") { unsafe { +it } } }
			}
			body { bodyBuilder() }
		}
	}
	return Resource(id = id, data = xhtml.encodeToByteArray(), href = href)
		.apply { mediaType = MediaTypes.XHTML }
}

/**
 * A page showing [image] as large as the reader's viewport allows, at [raster]'s aspect ratio. An SVG
 * wrapper is what scales a cover to the screen across EPUB 2 readers; CSS viewport units are not
 * reliable there. The class selectors outrank the book stylesheet, which is linked after this one.
 * The XHTML 1.1 DTD has no `svg` element, but OPS 2.0.1 permits inline SVG in content documents.
 */
private fun coverPageResource(projectName: String, image: PackagedImage, raster: ExportRaster): Resource =
	buildXhtmlResource(
		id = "cover",
		href = "cover.xhtml",
		title = projectName,
		css = "@page { margin: 0; } html { height: 100%; } " +
			"body.cover-page { height: 100%; margin: 0; padding: 0; text-align: center; } div.cover { height: 100%; } div.cover svg { display: block; }",
	) {
		classes = setOf("cover-page")
		val width = raster.widthPx
		val height = raster.heightPx
		val svg = "<svg xmlns=\"http://www.w3.org/2000/svg\" xmlns:xlink=\"http://www.w3.org/1999/xlink\" " +
			"version=\"1.1\" width=\"100%\" height=\"100%\" viewBox=\"0 0 $width $height\" " +
			"preserveAspectRatio=\"xMidYMid meet\">" +
			"<image width=\"$width\" height=\"$height\" xlink:href=\"${escapeXml(image.href)}\"/></svg>"
		div(classes = "cover") { unsafe { +svg } }
	}

private fun BODY.tocPageBody(contentsTitle: String, entries: List<TocEntry>) {
	classes = setOf("toc-page")
	h1(classes = "toc-title") { +contentsTitle }
	div(classes = "toc") {
		ol(classes = "toc-list") {
			entries.forEach { entry ->
				li(classes = "toc-item") {
					a(href = entry.href) { +entry.title }
				}
			}
		}
	}
}

private fun BODY.titlePageBody(projectName: String, authorName: String?) {
	classes = setOf("title-page")
	div(classes = "title-page-inner") {
		h1(classes = "book-title") { +projectName }
		hr(classes = "title-rule")
		if (!authorName.isNullOrBlank()) {
			p(classes = "book-author") { +authorName }
		}
	}
}

private fun BODY.chapterBody(
	chapterTitle: String,
	markdown: String,
	keepBlankLines: Boolean,
	images: Map<Int, PackagedImage>,
	imageNames: Map<Int, String>,
) {
	h1(classes = "chapter-title") { +chapterTitle }
	val htmlBody = ProseHtml.toHtml(markdown, GFMFlavourDescriptor(), keepBlankLines) { linkMap ->
		mapOf(MarkdownElementTypes.IMAGE to EpubImageProvider(linkMap, images, imageNames))
	}
	val xhtmlBody = htmlBody.selfCloseHtmlVoidTags()
	unsafe { +xhtmlBody }
}

/**
 * Writes a `hammer://image` reference to a packaged image as an `img` of it laid out as the reference
 * asks, described by the image's name, and one to an image that could not be packaged as the name
 * from [imageNames] in plain text, or as nothing without one: its alt text carries no meaning. Any
 * other image is written as its alt text, as an EPUB reader loads only resources packaged in the book.
 */
private class EpubImageProvider(
	linkMap: LinkMap,
	private val images: Map<Int, PackagedImage>,
	private val imageNames: Map<Int, String>,
) : ImageGeneratingProvider(linkMap, null) {
	private var standalone = StandaloneImages("")

	override fun renderLink(
		visitor: HtmlGenerator.HtmlGeneratingVisitor,
		text: String,
		node: ASTNode,
		info: RenderInfo,
	) {
		if (standalone.text !== text) standalone = StandaloneImages(text)
		val imageId = ImageReferenceSyntax.parseId(unescapeXml(info.destination.toString()))
		val image = imageId?.let(images::get)
		when {
			// Written as an HTML void tag; selfCloseHtmlVoidTags closes it for XHTML.
			image != null -> {
				val src = "src=\"${image.href}\""
				val alt = "alt=\"${escapeXml(image.name)}\""
				val style = standalone.layoutOf(node)?.let(::layoutStyle)
				if (style == null) {
					visitor.consumeTagOpen(node, "img", src, alt)
				} else {
					visitor.consumeTagOpen(node, "img", src, alt, "style=\"$style\"")
				}
			}

			imageId != null -> imageNames[imageId]?.let { visitor.consumeHtml(escapeXml(it)) }
			else -> labelProvider.processNode(visitor, text, info.label)
		}
	}
}

/** The inline style for an image at [layout], or null for the default, which keeps the book's own size. */
private fun layoutStyle(layout: ImageLayout): String? {
	if (layout == ImageLayout.DEFAULT) return null
	// The stylesheet centres an image with auto margins; zeroing one side's puts it against that side.
	val side = layout.align?.let { ";margin-${it.key}:0" }.orEmpty()
	return "width:${layout.widthPercentOrDefault}%$side"
}

internal fun escapeXml(value: String): String = value
	.replace("&", "&amp;")
	.replace("<", "&lt;")
	.replace(">", "&gt;")
	.replace("\"", "&quot;")

// The generator hands a destination over HTML-escaped.
private fun unescapeXml(value: String): String = value
	.replace("&quot;", "\"")
	.replace("&gt;", ">")
	.replace("&lt;", "<")
	.replace("&amp;", "&")

private fun packageImage(image: ExportImage): PackagedImage? {
	val extension = image.fileExtension.lowercase()
	val mimeType = ImageFormat.mimeType(extension) ?: return null
	// epub4kmp tells bitmaps apart by the identity of its own constants, so reuse them where one exists.
	val mediaType = MediaTypes.getMediaTypeByName(mimeType) ?: MediaType(mimeType, ".$extension")
	val href = "images/${image.id}.$extension"
	val resource = Resource(id = "img${image.id}", data = image.bytes, href = href)
		.apply { this.mediaType = mediaType }
	return PackagedImage(image.name, href, resource)
}

private val voidTagPattern = Regex(
	"""<(area|base|br|col|embed|hr|img|input|link|meta|param|source|track|wbr)\b([^>]*?)(?<!/)>""",
	RegexOption.IGNORE_CASE,
)

/** CommonMark's HtmlGenerator emits HTML5 void tags (`<br>`, `<img ...>`); EPUB content docs are parsed as XML. */
private fun String.selfCloseHtmlVoidTags(): String =
	voidTagPattern.replace(this) { m -> "<${m.groupValues[1]}${m.groupValues[2]}/>" }

/** Split on last whitespace; fall back to whole string as given name when no space present. */
private fun parseAuthor(fullName: String): Author {
	val trimmed = fullName.trim()
	val lastSpace = trimmed.lastIndexOf(' ')
	return if (lastSpace > 0) {
		Author(trimmed.substring(0, lastSpace), trimmed.substring(lastSpace + 1))
	} else {
		Author(trimmed, "")
	}
}
