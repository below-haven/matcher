package matcher.gui.ui.tab;

import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Queue;

import javafx.application.Platform;
import javafx.concurrent.Worker.State;
import javafx.scene.control.Tab;
import javafx.scene.web.WebView;

import matcher.core.Matcher;
import matcher.gui.MatcherGui;
import matcher.gui.srcprocess.HtmlUtil;
import matcher.gui.ui.IGuiComponent;
import matcher.model.config.Config;

abstract class WebViewTab extends Tab implements IGuiComponent.Selectable {
	protected WebViewTab(String text, String templatePath) {
		super(text);

		this.template = readTemplate(templatePath);
		webView.setCache(false);

		webView.getEngine().getLoadWorker().stateProperty().addListener((observable, oldValue, newValue) -> {
			if (newValue == State.SUCCEEDED) {
				loadPending = false;
				Runnable r;

				while ((r = pendingWebViewTasks.poll()) != null) {
					r.run();
				}
			}
		});

		setContent(webView);
	}

	protected void displayText(String text) {
		displayHtml(HtmlUtil.escape(text));
	}

	protected void displayHtml(String html) {
		html = template.replace("%text%", html)
				.replace("%theme_path%", MatcherGui.getThemeCss(Config.getTheme()).toExternalForm());

		// loadContent may leave the worker in SUCCEEDED until its next pulse. Mark
		// the load eagerly so navigation requested immediately afterwards is queued
		// for the new document rather than executed against the old one.
		contentGeneration++;
		loadPending = true;
		webView.getEngine().loadContent(html);
	}

	protected void select(String anchorId) {
		final int requestedGeneration = contentGeneration;

		addWebViewTask(() -> {
			Object result = webView.getEngine().executeScript("(function() {"
				+ "var newAnchor = document.getElementById('"+anchorId+"');"
				+ clearSelectionScript
				+ "if (newAnchor !== null) {"
				+ "newAnchor.classList.add('selected');"
				+ "var highlightRange = document.createRange();"
				+ "highlightRange.selectNodeContents(newAnchor);"
				+ "if (nativeSelection !== null) nativeSelection.addRange(highlightRange);"
				+ "window.getComputedStyle(newAnchor).backgroundColor;"
				+ "newAnchor.getBoundingClientRect();"
				+ "var scrollRoot = document.scrollingElement || document.documentElement || document.body;"
				+ "var requestedScrollTop = Math.max(0, newAnchor.getBoundingClientRect().top + scrollRoot.scrollTop - 16);"
				+ "newAnchor.scrollIntoView(true);"
				+ "scrollRoot.scrollTop = requestedScrollTop;"
				+ "window.scrollTo(0, requestedScrollTop);"
				+ "document.body.getBoundingClientRect();"
				+ "}"
				+ "window.anchorElem = newAnchor;"
				+ "return newAnchor !== null;"
				+ "})()");

			if (!Boolean.TRUE.equals(result)) {
				Matcher.LOGGER.warn("WebView '{}' could not find {} (requested document {}, current document {})",
						getText(), anchorId, requestedGeneration, contentGeneration);
			}

			invalidateRendering();
		});
	}

	protected void clearSelection() {
		addWebViewTask(() -> {
			webView.getEngine().executeScript("(function() {"
				+ clearSelectionScript
				+ "document.body.getBoundingClientRect();"
				+ "})()");
			invalidateRendering();
		});
	}

	private void invalidateRendering() {
		int generation = ++renderInvalidationGeneration;
		if (Double.isNaN(repaintBaseZoom)) repaintBaseZoom = webView.getZoom();
		webView.setZoom(webView.getZoom() == repaintBaseZoom ? repaintBaseZoom + repaintZoomDelta : repaintBaseZoom);
		webView.requestLayout();

		Platform.runLater(() -> {
			if (generation != renderInvalidationGeneration) return;

			webView.setZoom(repaintBaseZoom);
			repaintBaseZoom = Double.NaN;
			webView.requestLayout();
		});
	}

	protected double getScrollTop() {
		Object result;

		if (webView.getEngine().getLoadWorker().getState() == State.SUCCEEDED
				&& !loadPending
				&& (result = webView.getEngine().executeScript("(document.scrollingElement || document.documentElement || document.body).scrollTop")) instanceof Number) {
			return ((Number) result).doubleValue();
		} else {
			return 0;
		}
	}

	protected void setScrollTop(double value) {
		addWebViewTask(() -> webView.getEngine().executeScript("(document.scrollingElement || document.documentElement || document.body).scrollTop = "+value));
	}

	private void addWebViewTask(Runnable r) {
		if (!loadPending && webView.getEngine().getLoadWorker().getState() == State.SUCCEEDED) {
			r.run();
		} else {
			pendingWebViewTasks.add(r);
		}
	}

	protected void cancelWebViewTasks() {
		pendingWebViewTasks.clear();
	}

	private static String readTemplate(String name) {
		char[] buffer = new char[4000];
		int offset = 0;

		try (InputStream is = SourcecodeTab.class.getResourceAsStream("/"+name)) {
			if (is == null) throw new FileNotFoundException(name);

			Reader reader = new InputStreamReader(is, StandardCharsets.UTF_8);
			int len;

			while ((len = reader.read(buffer, offset, buffer.length - offset)) != -1) {
				offset += len;

				if (offset == buffer.length) buffer = Arrays.copyOf(buffer, buffer.length * 2);
			}

			return new String(buffer, 0, offset);
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}

	private final String template;
	private final WebView webView = new WebView();
	private final Queue<Runnable> pendingWebViewTasks = new ArrayDeque<>();
	private boolean loadPending;
	private double repaintBaseZoom = Double.NaN;
	private int contentGeneration;
	private int renderInvalidationGeneration;
	private static final String clearSelectionScript = "var selectedAnchors = document.querySelectorAll('.selected');"
			+ "for (var i = 0; i < selectedAnchors.length; i++) selectedAnchors[i].classList.remove('selected');"
			+ "var nativeSelection = window.getSelection();"
			+ "if (nativeSelection !== null) nativeSelection.removeAllRanges();"
			+ "window.anchorElem = null;";
	private static final double repaintZoomDelta = 0.000001;
}
