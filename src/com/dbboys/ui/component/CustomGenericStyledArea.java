package com.dbboys.ui.component;

import com.dbboys.app.AppExecutor;
import com.dbboys.app.AppState;
import com.dbboys.infra.i18n.I18n;
import com.dbboys.ui.icon.IconFactory;
import com.dbboys.ui.icon.IconPaths;
import com.dbboys.ui.dialog.AlertUtil;
import com.dbboys.ui.dialog.SqlExportManager;
import com.dbboys.ui.util.MenuItemUtil;
import com.dbboys.ui.notification.NotificationUtil;
import com.dbboys.ui.util.TabpaneUtil;
import javafx.application.Platform;
import javafx.beans.binding.Bindings;
import javafx.beans.property.SimpleStringProperty;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.*;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;
import javafx.scene.input.KeyCode;
import javafx.scene.input.MouseButton;
import javafx.scene.input.MouseEvent;
import javafx.scene.input.ScrollEvent;
import javafx.scene.layout.StackPane;
import javafx.scene.Parent;
import javafx.scene.text.Text;
import javafx.scene.text.TextFlow;
import javafx.stage.FileChooser;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.fxmisc.richtext.GenericStyledArea;
import org.fxmisc.richtext.model.SegmentOps;
import org.fxmisc.richtext.model.StyledSegment;
import org.fxmisc.richtext.model.TextOps;
import org.reactfx.util.Either;

import javax.swing.filechooser.FileSystemView;
import java.io.File;
import java.util.concurrent.atomic.AtomicBoolean;
import java.io.IOException;
import java.net.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.*;
import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.Function;

public class CustomGenericStyledArea extends GenericStyledArea {
    private static final Logger log = LogManager.getLogger(CustomGenericStyledArea.class);
    private static final String EMBEDDED_CONTEXT_MENU_NODE_KEY = "custom.embeddedContextMenuNode";
    public static final Set<String> DOC_TYPES = Set.of(
            "zip", "rar", "7z", "exe", "pdf", "doc", "docx", "xls", "xlsx",
            "png", "jpg", "jpeg", "gif", "bmp", "mp3", "mp4", "avi",
            "mkv", "txt", "csv", "json", "xml", "iso", "tar", "gz", "tar.gz",
            "sh", "chm", "jar", "yml"
    );
    public static final int MAX_TABLE_MEASURE_ROWS = 120;
    public static final double MAX_MARKDOWN_TABLE_HEIGHT = 420.0;
    public static final String LINK_STYLE = "-fx-fill:-color-accent-3; -fx-underline: true; -fx-cursor: hand;";
    public static final String INVALID_LINK_STYLE = "-fx-fill: -color-danger-7; -fx-underline: true;-fx-cursor: hand;-fx-strikethrough: true;";
    private static final int MAX_LINK_CHECK_CACHE = 512;
    private static final long VALID_LINK_CACHE_TTL_MS = 30 * 60 * 1000L;
    private static final long INVALID_LINK_CACHE_TTL_MS = 5 * 60 * 1000L;
    private static final Map<String, LinkCheckResult> LINK_CHECK_CACHE = new LinkedHashMap<>(64, 0.75f, true);
    private static final Map<String, List<Text>> LINK_CHECK_PENDING = new HashMap<>();
    private final List<javafx.beans.value.ChangeListener<Number>> renderWidthListeners = new ArrayList<>();
    public int[] headingCounters = new int[6]; // 索引0对应H1，1对应H2，以此类推
    public Runnable onSearchRequest = () -> {};
    public  CustomShortcutMenuItem codeAreaSearchItem = MenuItemUtil.createMenuItemI18n("genericstyled.menu.search", "Ctrl+F", IconFactory.group(IconPaths.MAIN_SEARCH, 0.6));
    public  ContextMenu contextMenu = new CustomContextMenu();
    public  CustomShortcutMenuItem modifyItem = MenuItemUtil.createMenuItemI18n("genericstyled.menu.modify", "Ctrl+Enter", IconFactory.group(IconPaths.RESULTSET_EDITABLE, 0.65));
    public  CustomShortcutMenuItem copyItem = MenuItemUtil.createMenuItemI18n("genericstyled.menu.copy", "Ctrl+C", IconFactory.group(IconPaths.COPY, 0.7));
    public File markdownFile;

    /** 便捷构造：无文件上下文时使用临时占位文件名。 */
    public CustomGenericStyledArea() {
        this(new File("inline.md"));
    }

    public static class NodeSegmentOps implements SegmentOps<Node, String> {
        @Override
        public int length(javafx.scene.Node seg) {
            return 1;
        }

        @Override
        public char charAt(javafx.scene.Node seg, int index) {
            return '\ufffc';
        }

        @Override
        public String getText(javafx.scene.Node seg) {
            return "\ufffc";
        }

        @Override
        public javafx.scene.Node subSequence(javafx.scene.Node seg, int start, int end) {
            return seg;
        }

        @Override
        public javafx.scene.Node subSequence(javafx.scene.Node seg, int index) {
            return seg;
        }

        @Override
        public Optional<Node> joinSeg(javafx.scene.Node left, javafx.scene.Node right) {
            return Optional.empty();
        }

        @Override
        public javafx.scene.Node createEmptySeg() {
            return new Text("");
        }
    }


    public CustomGenericStyledArea(File markdownFile){
        this.markdownFile=markdownFile;

        TextOps<String, String> textOps = SegmentOps.styledTextOps();
        NodeSegmentOps nodeOps = new CustomGenericStyledArea.NodeSegmentOps();
        TextOps<Either<String, javafx.scene.Node>, String> segmentOps = textOps._or(nodeOps, (node, style) -> Optional.empty());

        // 使用集合来存储段落样式
        BiConsumer<TextFlow, String> paragraphStyler = (textFlow, style) -> {
            if (style != null && !style.isEmpty()) {
                textFlow.setStyle(style); // 例如行间距
            }
        };
        Function<StyledSegment<Either<String, Node>, String>, Node> nodeFactory = seg -> {
            Either<String, javafx.scene.Node> e = seg.getSegment();
            if (e.isLeft()) {
                Text t = new Text(e.getLeft());

                // 应用内联样式
                String segStyle = seg.getStyle();
                if (segStyle != null && !segStyle.isEmpty()) {
                    if (segStyle.startsWith("link:")) {
                        String rawUrl = extractLinkUrl(segStyle);
                        boolean isHttpLink = isHttpUrl(rawUrl);
                        boolean isMailto = rawUrl.toLowerCase(Locale.ROOT).startsWith("mailto:");
                        boolean isAnchor = rawUrl.startsWith("#");
                        Path localPath = (isHttpLink || isMailto || isAnchor)
                                ? null : MarkdownAstSupport.resolveLocalPath(markdownFile, rawUrl);
                        String url = isHttpLink || isMailto ? rawUrl
                                : (localPath != null ? localPath.toString() : rawUrl);
                        String ext = getFileExtension(rawUrl);
                        t.setStyle(LINK_STYLE);
                        applyLinkValidation(t, rawUrl, localPath, url, isHttpLink, isMailto, isAnchor);

                        CustomShortcutMenuItem saveAsItem = MenuItemUtil.createMenuItemI18n("genericstyled.menu.save_as", IconFactory.group(IconPaths.GENERIC_SAVE_AS, 0.6));
                        CustomShortcutMenuItem copyLinkItem = MenuItemUtil.createMenuItemI18n("genericstyled.menu.copy_link", IconFactory.group(IconPaths.COPY, 0.7));
                        ContextMenu linkContextMenu = new CustomContextMenu();
                        linkContextMenu.getItems().addAll(saveAsItem, copyLinkItem);
                        copyLinkItem.setOnAction(ev -> {
                            Clipboard clipboard = Clipboard.getSystemClipboard();
                            ClipboardContent content = new ClipboardContent();
                            content.putString(url);
                            clipboard.setContent(content);
                            NotificationUtil.showMainNotification(I18n.t("genericstyled.notice.link_copied"));
                        });
                        boolean localFileAvailable = localPath != null && Files.isRegularFile(localPath);
                        boolean canSaveLink = (isHttpLink && (DOC_TYPES.contains(ext) || "md".equals(ext))) || localFileAvailable;
                        if (canSaveLink) {
                            saveAsItem.setOnAction(ev -> {
                                FileChooser fileChooser = new FileChooser();
                                fileChooser.setTitle(I18n.t("genericstyled.filechooser.save_link_content"));
                                String defaultName;
                                try {
                                    defaultName = localFileAvailable
                                            ? localPath.getFileName().toString()
                                            : resolveDownloadFileName(url, true);
                                } catch (Exception ex) {
                                    log.error(ex.getMessage(), ex);
                                    AlertUtil.CustomAlert(I18n.t("genericstyled.alert.download_error"), ex.getMessage());
                                    return;
                                }
                                fileChooser.setInitialFileName(defaultName);
                                fileChooser.setInitialDirectory(com.dbboys.ui.util.BrowsePathUtil.defaultDesktopDirectory());
                                File file = fileChooser.showSaveDialog(AppState.getWindow());
                                if (file != null) {
                                    try {
                                        if (localFileAvailable) {
                                            Files.copy(localPath, file.toPath(), StandardCopyOption.REPLACE_EXISTING);
                                        } else {
                                            SqlExportManager.addDownload(url, file, true, null);
                                        }
                                    } catch (Exception ex) {
                                        log.error("Save link target failed", ex);
                                        AlertUtil.CustomAlert(I18n.t("common.error"), ex.getMessage());
                                    }
                                }
                            });
                        } else {
                            saveAsItem.setDisable(true);
                        }
                        t.setOnContextMenuRequested(event -> {
                            linkContextMenu.show(t, event.getScreenX(), event.getScreenY());
                            event.consume();
                        });
                        t.setOnMouseClicked(event -> {
                            if (event.getButton() == MouseButton.PRIMARY && event.getClickCount() == 1) {
                                if (isHttpLink && DOC_TYPES.contains(ext)) {
                                    File desktopDir = FileSystemView.getFileSystemView().getHomeDirectory();
                                    String defaultName;
                                    try {
                                        defaultName = resolveDownloadFileName(url, true);
                                    } catch (Exception ex) {
                                        log.error(ex.getMessage(), ex);
                                        AlertUtil.CustomAlert(I18n.t("genericstyled.alert.download_error"), ex.getMessage());
                                        return;
                                    }

                                    File saveFile = new File(desktopDir, defaultName);
                                    File saveFileTemp = new File(desktopDir, defaultName + ".download");
                                    if (saveFile.exists()) {
                                        AlertUtil.CustomAlert(I18n.t("common.error"), I18n.t("genericstyled.error.desktop_file_exists"));
                                    } else if (saveFileTemp.exists()) {
                                        AlertUtil.CustomAlert(I18n.t("common.error"), I18n.t("genericstyled.error.file_downloading"));
                                    } else {
                                        NotificationUtil.showMainNotification(I18n.t("genericstyled.notice.download_to_desktop"));
                                        SqlExportManager.addDownload(url, saveFile, true, null);
                                    }
                                } else if (!isAnchor) {
                                    openUrl(url);
                                }
                                event.consume();
                            }
                        });
                    } else if (segStyle.contains("title")) {
                        ContextMenu contextMenu = new CustomContextMenu();
                        CustomShortcutMenuItem copyItem = MenuItemUtil.createMenuItemI18n("genericstyled.menu.copy_simple", IconFactory.group(IconPaths.COPY, 0.7));
                        contextMenu.getItems().addAll(copyItem);
                        CustomUserTextField customUserTextField = new CustomUserTextField();
                        customUserTextField.setEditable(false);
                        customUserTextField.setText(e.getLeft());
                        customUserTextField.getStyleClass().add("markdown-title-field");
                        if (AppState.getSqlTabPane() != null) {
                            customUserTextField.prefWidthProperty().bind(
                                    Bindings.subtract(AppState.getSqlTabPane().widthProperty(), 10)
                            );
                        }
                        customUserTextField.focusedProperty().addListener((obs, oldFocus, newFocus) -> {
                            if (!newFocus) {
                                customUserTextField.deselect();
                            } else {
                                Node p = customUserTextField.getParent();
                                while (p != null && !(p instanceof CustomGenericStyledArea)) {
                                    p = p.getParent();
                                }
                                if (p instanceof CustomGenericStyledArea area) {
                                    area.deselect();
                                }
                            }
                        });
                        copyItem.setOnAction(event1 -> {
                            if (!customUserTextField.getSelectedText().isEmpty()) {
                                customUserTextField.copy();
                            } else {
                                Clipboard clipboard = Clipboard.getSystemClipboard();
                                ClipboardContent content = new ClipboardContent();
                                content.putString(customUserTextField.getText());
                                clipboard.setContent(content);
                                NotificationUtil.showMainNotification(I18n.t("genericstyled.notice.title_copied"));
                            }
                        });

                        customUserTextField.setAlignment(Pos.CENTER);
                        customUserTextField.setContextMenu(contextMenu);
                        return customUserTextField;
                    } else if (segStyle.startsWith("heading-")) {
                        t.getStyleClass().add("markdown-" + segStyle);
                    } else {
                        if (segStyle.contains("code-inline")) {
                            t.getStyleClass().add("markdown-inline-code");
                        }
                        if (segStyle.contains("bold")) {
                            t.getStyleClass().add("markdown-bold");
                        }
                        if (segStyle.contains("italic")) {
                            t.getStyleClass().add("markdown-italic");
                        }
                        if (segStyle.contains("blockquote")) {
                            t.getStyleClass().add("markdown-quote");
                        }
                    }
                }
                return t;
            } else {
                return e.getRight();
            }
        };
        super("",// 默认段落样式
                paragraphStyler,
                "",
                segmentOps,
                nodeFactory);
        //setParagraphGraphicFactory(LineNumberFactory.get(this));
        getStyleClass().add("CustomGenericStyledArea");
        setEditable(false);
        setWrapText(true);
        getStyleClass().add("markdown-styled-area");
    
        setOnKeyPressed(event -> {
            if (event.isControlDown() && event.getCode() == KeyCode.ENTER) {
                modifyItem.fire();
            }
            if(event.isControlDown()&&event.getCode() == KeyCode.F){
                onSearchRequest.run();
            }
        });
        contextMenu.getItems().addAll(modifyItem,codeAreaSearchItem,copyItem);
        //正文内容邮件后，在textarea右键，正文右键菜单不会自动隐藏，加此监听
        focusedProperty().addListener((obs, oldFocus, newFocus) -> {
            if (!newFocus) {
                contextMenu.hide();
            }
        });

        copyItem.setOnAction(event -> {
            if(!getSelectedText().isEmpty()){
                copy();
            }
        });
        setContextMenu(contextMenu);

        contextMenu.setOnShowing(event -> {
            if(getSelectedText().isEmpty()){
                copyItem.setDisable(true);
            }else{
                copyItem.setDisable(false);
            }
        });
        codeAreaSearchItem.setOnAction(event -> onSearchRequest.run());

    }

    protected CustomInfoCodeArea createCodeBlockArea(String code) {
        CustomInfoCodeArea codeArea = new CustomInfoCodeArea();
        markEmbeddedContextMenuNode(codeArea);
        codeArea.replaceText(code == null ? "" : code);
        codeArea.setWrapText(false);
        codeArea.setEditable(false);
        codeArea.setParagraphGraphicFactory(null);
        codeArea.getStyleClass().add("markdown-code-block");
 
        updateCodeBlockHeight(codeArea);
        bindCodeBlockWidth(codeArea);
        bindCodeBlockScroll(codeArea);
        // 右键点击代码块时保留焦点与选中；其它失焦再清理选中
        AtomicBoolean suppressClearOnFocusLoss = new AtomicBoolean(false);
        codeArea.addEventFilter(MouseEvent.MOUSE_PRESSED, e -> {
            if (e.getButton() == MouseButton.SECONDARY) {
                suppressClearOnFocusLoss.set(true);
            } else {
                suppressClearOnFocusLoss.set(false);
            }
        });
        codeArea.focusedProperty().addListener((obs, oldFocus, newFocus) -> {
            if (newFocus) {
                deselect();
            } else {
                if (!suppressClearOnFocusLoss.get()) {
                    codeArea.deselect();
                }
                suppressClearOnFocusLoss.set(false);
            }
        });
        return codeArea;
    }

    protected void bindCodeBlockWidth(CustomInfoCodeArea codeArea) {
        if (AppState.getSqlTabPane() != null) {
            codeArea.prefWidthProperty().bind(Bindings.subtract(AppState.getSqlTabPane().widthProperty(), 8));
        }
    }

    protected static void updateCodeBlockHeight(CustomInfoCodeArea codeArea) {
        int lines = Math.max(codeArea.getParagraphs().size(), 1);
        double lineHeight = 12;
        double height = Math.max(16, Math.ceil(lines * lineHeight + 8));
        codeArea.setPrefHeight(height);
        codeArea.setMinHeight(height);
        codeArea.setMaxHeight(height);
    }

    protected void bindCodeBlockScroll(CustomInfoCodeArea codeArea) {
        codeArea.addEventFilter(ScrollEvent.SCROLL, event -> {
            Parent parent = codeArea.getParent();
            if (parent != null) {
                parent.fireEvent(event.copyFor(parent, parent));
                event.consume();
            }
        });
    }

    private static final double UNIFORM_IMAGE_DISPLAY_WIDTH = 500.0;
    private static final double IMAGE_DECODE_MAX_WIDTH = 1200.0;

    protected Node createImageNode(String imgUrl) {
        ImageView imgView = new ImageView(new Image(IconPaths.FAILED_IMAGE));
        imgView.setPreserveRatio(true);
        imgView.setFitWidth(64);
        imgView.setFitHeight(64);
        StackPane pane = new StackPane(imgView);
        pane.setAlignment(Pos.CENTER);
        markEmbeddedContextMenuNode(pane);
        pane.prefWidthProperty().bind(widthProperty());
        try {
            String cleanUrl = imgUrl == null ? "" : imgUrl.trim();
            boolean http = isHttpUrl(cleanUrl);
            Path localPath = http ? null : MarkdownAstSupport.resolveLocalPath(markdownFile, cleanUrl);
            if (http) {
                // 网络图片后台加载，限制解码宽度避免原图全尺寸像素常驻
                Image netImage = new Image(cleanUrl, IMAGE_DECODE_MAX_WIDTH, 0, true, true, true);
                imageLoadSizeCallback(netImage, imgView, true, () -> onImageLoaded());
                installNetworkImageContextMenu(pane, cleanUrl);
            } else if (localPath != null && Files.isRegularFile(localPath)) {
                // 本地图片同步解码并在插入段落前定好最终尺寸，避免滚动到底部时高度跳变引发布局震荡
                Image localImage = new Image(localPath.toUri().toString(), IMAGE_DECODE_MAX_WIDTH, 0, true, true, false);
                if (!localImage.isError() && localImage.getWidth() > 0) {
                    imgView.setImage(localImage);
                    applyFixedImageSize(imgView, localImage);
                }
                installLocalImageContextMenu(pane, imgView, localPath);
            }
        } catch (Exception e) {
            log.error(e.getMessage(), e);
        }
        return pane;
    }

    private void imageLoadSizeCallback(Image image, ImageView imgView, boolean isHttp, Runnable onLoaded) {
        if (image.getProgress() >= 1.0 || image.isError()) {
            applyLoadedImage(image, imgView, onLoaded);
            return;
        }
        javafx.beans.value.ChangeListener<Number> listener = new javafx.beans.value.ChangeListener<>() {
            @Override
            public void changed(javafx.beans.value.ObservableValue<? extends Number> obs, Number oldVal, Number newVal) {
                if (newVal != null && (newVal.doubleValue() >= 1.0 || image.isError())) {
                    image.progressProperty().removeListener(this);
                    applyLoadedImage(image, imgView, onLoaded);
                }
            }
        };
        image.progressProperty().addListener(listener);
    }

    private void applyLoadedImage(Image image, ImageView imgView, Runnable onLoaded) {
        if (image.isError() || image.getWidth() <= 0) {
            imgView.setImage(new Image(IconPaths.FAILED_IMAGE));
            imgView.setFitWidth(64);
            imgView.setFitHeight(64);
        } else {
            imgView.setImage(image);
            applyFixedImageSize(imgView, image);
            onLoaded.run();
        }
    }

    private static void applyFixedImageSize(ImageView imgView, Image image) {
        double iw = image.getWidth();
        double ih = image.getHeight();
        double w = UNIFORM_IMAGE_DISPLAY_WIDTH;
        double h = ih * (w / iw);
        imgView.setFitWidth(w);
        imgView.setFitHeight(h);
    }

    protected void onImageLoaded() {
    }

    public void registerRenderWidthListener(javafx.beans.value.ChangeListener<Number> listener) {
        if (listener != null) {
            renderWidthListeners.add(listener);
            widthProperty().addListener(listener);
        }
    }

    /** 释放本次渲染挂到宿主宽度属性上的监听器，防止重复渲染时旧表格/图片节点被残留引用。 */
    public void releaseRenderResources() {
        for (javafx.beans.value.ChangeListener<Number> listener : renderWidthListeners) {
            widthProperty().removeListener(listener);
        }
        renderWidthListeners.clear();
    }

    @Override
    public void clear() {
        releaseRenderResources();
        super.clear();
    }

    private void installNetworkImageContextMenu(StackPane pane, String imgUrl) {
        CustomShortcutMenuItem saveAsItem = MenuItemUtil.createMenuItemI18n("genericstyled.menu.image_save_as", IconFactory.group(IconPaths.GENERIC_SAVE_AS, 0.6));
        CustomShortcutMenuItem copyLinkItem = MenuItemUtil.createMenuItemI18n("genericstyled.menu.copy_link", IconFactory.group(IconPaths.COPY, 0.7));
        ContextMenu contextMenu = new CustomContextMenu(saveAsItem, copyLinkItem);
        saveAsItem.setOnAction(event -> saveImageAs(imgUrl, true));
        copyLinkItem.setOnAction(event -> {
            Clipboard clipboard = Clipboard.getSystemClipboard();
            ClipboardContent content = new ClipboardContent();
            content.putString(imgUrl);
            clipboard.setContent(content);
            NotificationUtil.showMainNotification(I18n.t("genericstyled.notice.link_copied"));
        });
        pane.setOnContextMenuRequested(event -> {
            contextMenu.show(pane, event.getScreenX(), event.getScreenY());
            event.consume();
        });
    }

    private void installLocalImageContextMenu(StackPane pane, ImageView imgView, Path path) {
        CustomShortcutMenuItem saveAsItem = MenuItemUtil.createMenuItemI18n("genericstyled.menu.image_save_as", IconFactory.group(IconPaths.GENERIC_SAVE_AS, 0.6));
        CustomShortcutMenuItem copyImageItem = MenuItemUtil.createMenuItemI18n("genericstyled.menu.copy_image", IconFactory.group(IconPaths.COPY, 0.7));
        ContextMenu contextMenu = new CustomContextMenu(saveAsItem, copyImageItem);
        saveAsItem.setOnAction(event -> saveImageAs(path.toString(), false));
        copyImageItem.setOnAction(event -> {
            Image image = imgView.getImage();
            if (image == null) {
                return;
            }
            Clipboard clipboard = Clipboard.getSystemClipboard();
            ClipboardContent content = new ClipboardContent();
            content.putImage(image);
            clipboard.setContent(content);
            NotificationUtil.showMainNotification(I18n.t("genericstyled.notice.image_copied"));
        });
        pane.setOnContextMenuRequested(event -> {
            contextMenu.show(pane, event.getScreenX(), event.getScreenY());
            event.consume();
        });
    }

    private void saveImageAs(String source, boolean isHttpLink) {
        FileChooser fileChooser = new FileChooser();
            File desktopDir = new File(System.getProperty("user.home") + File.separator + "Desktop");
            if (desktopDir.exists()) fileChooser.setInitialDirectory(desktopDir);
        fileChooser.setTitle(I18n.t("genericstyled.filechooser.image_save_as"));
        try {
            fileChooser.setInitialFileName(resolveDownloadFileName(source, isHttpLink));
        } catch (Exception ex) {
            log.error(ex.getMessage(), ex);
            AlertUtil.CustomAlert(I18n.t("genericstyled.alert.download_error"), ex.getMessage());
            return;
        }
        fileChooser.getExtensionFilters().addAll(
                new FileChooser.ExtensionFilter(I18n.t("genericstyled.filechooser.image_files"), "*.png", "*.jpg", "*.jpeg", "*.gif"),
                new FileChooser.ExtensionFilter(I18n.t("genericstyled.filechooser.all_files"), "*.*")
        );
        fileChooser.setInitialDirectory(com.dbboys.ui.util.BrowsePathUtil.defaultDesktopDirectory());
        File file = fileChooser.showSaveDialog(AppState.getWindow());
        if (file != null) {
            try {
                if (!isHttpLink) {
                    Files.copy(Paths.get(source), file.toPath(), StandardCopyOption.REPLACE_EXISTING);
                } else {
                    SqlExportManager.addDownload(source, file, true, null);
                }
            } catch (Exception ex) {
                log.error("Save image failed", ex);
                AlertUtil.CustomAlert(I18n.t("common.error"), ex.getMessage());
            }
        }
    }

    public void setOnSearchRequest(Runnable onSearchRequest) {
        this.onSearchRequest = onSearchRequest == null ? () -> {} : onSearchRequest;
    }

    public void parseMarkdownWithStyles(String markdown) {
        clear();
        headingCounters = new int[6];
        MarkdownAstRenderer.render(this, markdown == null ? "" : markdown, markdownRenderOptions());
        onMarkdownRendered();
    }

    protected MarkdownAstRenderer.Options markdownRenderOptions() {
        return new MarkdownAstRenderer.Options(true, true, 10);
    }

    protected void onMarkdownRendered() {
    }

    public static void openUrl(String url) {
        try {
            if (url == null || url.isBlank()) return;

            // 清理掉前后空格、换行符、隐藏字符

            url = url.strip();
            url = url.replaceAll("[\\r\\n\\t]", "");

            if (isHttpUrl(url) || url.toLowerCase(Locale.ROOT).startsWith("mailto:")) {
                URI uri = new URI(url);
                java.awt.Desktop.getDesktop().browse(uri);
            } else {
                File file = new File(url).getAbsoluteFile();
                if(file.exists()){
                    String lowerPath = file.getName().toLowerCase(Locale.ROOT);
                    if (lowerPath.endsWith(".md") || lowerPath.endsWith(".markdown")) {
                        TabpaneUtil.addCustomMarkdownTab(file, false);
                    } else {
                        java.awt.Desktop.getDesktop().open(file);
                    }
                }else{
                    String finalUrl = url;
                    Platform.runLater(() -> {
                        AlertUtil.CustomAlert(I18n.t("common.error"), String.format(I18n.t("genericstyled.error.file_not_found"), finalUrl));
                    });
                }


            }


        } catch (Exception e) {
            log.error("Operation failed", e);
        }
    }


    /**
     * 根据表格数据生成JavaFX TableView组件
     */
    public Node createTableView(List<List<String>> tableRows) {
        CustomTableView<List<String>> tableView = new CustomTableView<>();
        markEmbeddedContextMenuNode(tableView);
        tableView.getStyleClass().add("MarkdownTableView");
        tableView.setTableMenuButtonVisible(false);
        // RichTextFX 首次嵌入表头时不会重新解析表头的 looked-up color，挂载后刷新一次主题色。
        tableView.sceneProperty().addListener((obs, oldScene, newScene) -> {
            if (newScene != null) {
                Platform.runLater(() -> refreshMarkdownTableHeaderLabels(tableView));
            }
        });
        tableView.skinProperty().addListener((obs, oldSkin, newSkin) -> {
            if (newSkin != null) {
                Platform.runLater(() -> refreshMarkdownTableHeaderLabels(tableView));
            }
        });

        final double fixedCellSize = 22.0;
        tableView.setFixedCellSize(fixedCellSize);

        List<String> headers = tableRows.get(0);
        Text measure = new Text();
        measure.setFont(javafx.scene.text.Font.font("System", 11));
        final int maxMeasureChars = 280;
        final double maxColWidth = 420;

        double[] naturalColWidth = new double[headers.size()];
        int sampleEndRow = Math.min(tableRows.size(), MAX_TABLE_MEASURE_ROWS + 1);
        for (int c = 0; c < headers.size(); c++) {
            String h = headers.get(c) == null ? "" : headers.get(c);
            measure.setText(h.length() > maxMeasureChars ? h.substring(0, maxMeasureChars) : h);
            double w = Math.min(measure.getLayoutBounds().getWidth() + 20, maxColWidth);
            naturalColWidth[c] = Math.max(w, 44);
            for (int r = 1; r < sampleEndRow; r++) {
                List<String> row = tableRows.get(r);
                String v = (c < row.size() && row.get(c) != null) ? row.get(c) : "";
                if (v.length() > maxMeasureChars) {
                    v = v.substring(0, maxMeasureChars);
                }
                measure.setText(v);
                w = Math.min(measure.getLayoutBounds().getWidth() + 20, maxColWidth);
                naturalColWidth[c] = Math.max(naturalColWidth[c], Math.max(w, 44));
            }
        }

        for (int i = 0; i < headers.size(); i++) {
            final int columnIndex = i;
            TableColumn<List<String>, String> column = new TableColumn<>(headers.get(i));
            column.setCellFactory(col -> new CustomTableCell<>());
            column.setCellValueFactory(cellData -> {
                List<String> rowData = cellData.getValue();
                String value = (columnIndex < rowData.size()) ? rowData.get(columnIndex) : "";
                return new SimpleStringProperty(value);
            });
            column.setSortable(false);
            column.setReorderable(false);
            column.setResizable(false);
            tableView.getColumns().add(column);
        }

        for (int i = 1; i < tableRows.size(); i++) {
            tableView.getItems().add(tableRows.get(i));
        }

        int dataRowCount = tableView.getItems().size();
        double headerBand = 26;
        // 比表头+行高略收 5px，避免视觉/布局上偏高
        double totalHeight = Math.min(headerBand + dataRowCount * fixedCellSize + 4, MAX_MARKDOWN_TABLE_HEIGHT);
        tableView.setPrefHeight(totalHeight);
        tableView.setMaxHeight(totalHeight);
        tableView.setMinHeight(totalHeight);

        tableView.setColumnResizePolicy(TableView.UNCONSTRAINED_RESIZE_POLICY);

        final int colCount = headers.size();
        Runnable relayout = () -> layoutMarkdownTableView(tableView, naturalColWidth, colCount, this);
        relayout.run();
        Platform.runLater(() -> {
            if (tableView.getParent() != null) {
                relayout.run();
            }
        });
        registerRenderWidthListener((obs, o, n) -> {
            if (tableView.getParent() != null) {
                Platform.runLater(relayout);
            }
        });

        tableView.focusedProperty().addListener((obs, oldFocus, newFocus) -> {
            if (!newFocus) {
                tableView.getSelectionModel().clearSelection();
            } else {
                deselect();
            }
        });

        return tableView;
    }

    private static void refreshMarkdownTableHeaderLabels(CustomTableView<?> tableView) {
        for (Node node : tableView.lookupAll(".column-header .label")) {
            if (!(node instanceof Label label)) {
                continue;
            }
            String style = label.getStyle();
            if (style != null && style.contains("-fx-text-fill")) {
                continue;
            }
            String trimmed = style == null ? "" : style.stripTrailing();
            String prefix = trimmed.isEmpty() ? "" : trimmed.endsWith(";") ? trimmed + " " : trimmed + "; ";
            label.setStyle(prefix + "-fx-text-fill: -color-table-header-fg;");
        }
    }

    protected static void markEmbeddedContextMenuNode(Node node) {
        if (node != null) {
            node.getProperties().put(EMBEDDED_CONTEXT_MENU_NODE_KEY, Boolean.TRUE);
        }
    }

    protected static boolean isEmbeddedContextMenuTarget(Object target, Node host) {
        if (!(target instanceof Node node)) {
            return false;
        }
        Node current = node;
        while (current != null && current != host) {
            if (Boolean.TRUE.equals(current.getProperties().get(EMBEDDED_CONTEXT_MENU_NODE_KEY))) {
                return true;
            }
            current = current.getParent();
        }
        return false;
    }

    /** Markdown 表格：行号列 + 数据列按内容宽度布局，超出宿主宽度时等比压缩，避免内部滚动条。 */
    private static void layoutMarkdownTableView(
            CustomTableView<List<String>> tableView,
            double[] naturalColWidth,
            int numDataCols,
            CustomGenericStyledArea host) {
        if (tableView.getColumns().size() < numDataCols + 1) {
            return;
        }
        final double rowNumW = tableView.getRowNumberColumnPreferredWidth();
        TableColumn<List<String>, ?> rowCol = tableView.getColumns().get(0);
        rowCol.setPrefWidth(rowNumW);

        double sumNatural = 0;
        for (int i = 0; i < numDataCols; i++) {
            sumNatural += naturalColWidth[i];
        }

        double pw = host != null ? host.getWidth() : 0;
        if (pw <= 0) {
            pw = 640;
        }
        // 宽度贴合宿主：减少额外预留，避免左右多出几像素
        double maxTable = Math.max(200, pw - 8);
        double dataBudget = Math.max(120, maxTable - rowNumW);
        double scale = sumNatural > dataBudget && sumNatural > 0 ? dataBudget / sumNatural : 1.0;

        double dataSum = 0;
        for (int i = 0; i < numDataCols; i++) {
            double w = Math.max(naturalColWidth[i] * scale, 36);
            TableColumn<List<String>, ?> col = tableView.getColumns().get(i + 1);
            col.setPrefWidth(w);
            col.setMinWidth(32);
            dataSum += w;
        }
        // 去掉额外 +10，宽度与内容和宿主宽度更贴合
        double totalW = Math.min(rowNumW + dataSum, maxTable);
        tableView.setPrefWidth(totalW);
        tableView.setMinWidth(totalW);
        tableView.setMaxWidth(totalW);
    }

    private static String getFileExtension(String url) {
        if (url == null) {
            return "";
        }
        String clean = url;
        int queryIdx = clean.indexOf('?');
        if (queryIdx >= 0) {
            clean = clean.substring(0, queryIdx);
        }
        int hashIdx = clean.indexOf('#');
        if (hashIdx >= 0) {
            clean = clean.substring(0, hashIdx);
        }
        int slashIdx = Math.max(clean.lastIndexOf('/'), clean.lastIndexOf('\\'));
        int dot = clean.lastIndexOf('.');
        if (dot <= slashIdx || dot == clean.length() - 1) {
            return "";
        }
        return clean.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    private static String extractLinkUrl(String style) {
        if (style == null || !style.startsWith("link:")) {
            return "";
        }
        String value = style.substring("link:".length());
        return value.endsWith(";") ? value.substring(0, value.length() - 1) : value;
    }

    private static boolean isHttpUrl(String url) {
        return MarkdownAstSupport.isHttpUrl(url);
    }

    private record LinkCheckResult(boolean valid, long timeMillis) {}

    private static void applyLinkValidation(Text textNode, String rawUrl, Path localPath,
                                            String resolvedUrl, boolean isHttpLink, boolean isMailto, boolean isAnchor) {
        if (isMailto || isAnchor) {
            return;
        }
        if (!isHttpLink) {
            // 非 http 且不是带协议 scheme 的链接按本地文件处理，检查绝对路径是否存在
            if (localPath != null && !Files.exists(localPath)) {
                textNode.setStyle(INVALID_LINK_STYLE);
            } else if (localPath == null && !hasUriScheme(rawUrl)) {
                textNode.setStyle(INVALID_LINK_STYLE);
            }
            return;
        }
        String url = resolvedUrl;
        if (shouldSkipStrictHttpValidation(url)) {
            return;
        }
        Boolean cached = getCachedLinkCheck(url);
        if (cached != null) {
            if (!cached) {
                textNode.setStyle(INVALID_LINK_STYLE);
            }
            return;
        }
        boolean startCheck;
        synchronized (LINK_CHECK_PENDING) {
            List<Text> pendingNodes = LINK_CHECK_PENDING.get(url);
            if (pendingNodes == null) {
                pendingNodes = new ArrayList<>();
                pendingNodes.add(textNode);
                LINK_CHECK_PENDING.put(url, pendingNodes);
                startCheck = true;
            } else {
                pendingNodes.add(textNode);
                startCheck = false;
            }
        }
        if (!startCheck) {
            return;
        }

        AppExecutor.runAsync(() -> {
            Boolean valid = false;
            try {
                HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
                conn.setRequestMethod("HEAD");
                conn.setInstanceFollowRedirects(false);
                conn.setConnectTimeout(3000);
                conn.setReadTimeout(3000);
                int code = conn.getResponseCode();
                if (isRedirect(code)) {
                    String location = conn.getHeaderField("Location");
                    if (location != null && !location.isEmpty()) {
                        valid = validateFinalUrl(buildRedirectUrl(url, location), 1);
                    }
                } else {
                    valid = isAcceptableHttpLinkStatus(code);
                }
                conn.disconnect();
            } catch (Exception ex) {
                log.debug("Link validation request failed for {}", url, ex);
                valid = false;
            }
            cacheLinkCheckResult(url, valid);

            List<Text> toUpdate;
            synchronized (LINK_CHECK_PENDING) {
                toUpdate = LINK_CHECK_PENDING.remove(url);
            }
            if (Boolean.FALSE.equals(valid) && toUpdate != null && !toUpdate.isEmpty()) {
                Platform.runLater(() -> {
                    for (Text node : toUpdate) {
                        node.setStyle(INVALID_LINK_STYLE);
                    }
                });
            }
        });
    }

    private static boolean hasUriScheme(String url) {
        if (url == null) {
            return false;
        }
        // 排除 C: 这类 Windows 盘符（盘符只有一个字母）
        return url.matches("(?i)^[a-z][a-z0-9+.-]{1,}:.*");
    }

    private static Boolean getCachedLinkCheck(String url) {
        LinkCheckResult entry;
        synchronized (LINK_CHECK_CACHE) {
            entry = LINK_CHECK_CACHE.get(url);
        }
        if (entry == null) {
            return null;
        }
        long ttl = entry.valid() ? VALID_LINK_CACHE_TTL_MS : INVALID_LINK_CACHE_TTL_MS;
        if (System.currentTimeMillis() - entry.timeMillis() > ttl) {
            synchronized (LINK_CHECK_CACHE) {
                LINK_CHECK_CACHE.remove(url);
            }
            return null;
        }
        return entry.valid();
    }

    private static void cacheLinkCheckResult(String url, boolean valid) {
        synchronized (LINK_CHECK_CACHE) {
            LINK_CHECK_CACHE.put(url, new LinkCheckResult(valid, System.currentTimeMillis()));
            if (LINK_CHECK_CACHE.size() > MAX_LINK_CHECK_CACHE) {
                Iterator<String> it = LINK_CHECK_CACHE.keySet().iterator();
                if (it.hasNext()) {
                    it.next();
                    it.remove();
                }
            }
        }
    }

    private static boolean isAcceptableHttpLinkStatus(int code) {
        return (code >= 200 && code < 400) || code == HttpURLConnection.HTTP_UNAUTHORIZED
                || code == HttpURLConnection.HTTP_FORBIDDEN || code == HttpURLConnection.HTTP_BAD_METHOD;
    }

    private static boolean isRedirect(int code) {
        return code == HttpURLConnection.HTTP_MOVED_PERM
                || code == HttpURLConnection.HTTP_MOVED_TEMP
                || code == HttpURLConnection.HTTP_SEE_OTHER
                || code == 307
                || code == 308;
    }

    private static final int MAX_REDIRECTS = 3;

    private static Boolean validateFinalUrl(String url, int depth) {
        if (depth > MAX_REDIRECTS) {
            return false;
        }
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setRequestMethod("HEAD");
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(3000);
            conn.setReadTimeout(3000);
            int code = conn.getResponseCode();
            if (isRedirect(code)) {
                String location = conn.getHeaderField("Location");
                return location != null && !location.isEmpty()
                        && validateFinalUrl(buildRedirectUrl(url, location), depth + 1);
            }
            return isAcceptableHttpLinkStatus(code);
        } catch (Exception ex) {
            return false;
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    private static String buildRedirectUrl(String baseUrl, String location) {
        try {
            URL base = new URL(baseUrl);
            return new URL(base, location).toString();
        } catch (Exception ex) {
            return location;
        }
    }

    private static boolean shouldSkipStrictHttpValidation(String url) {
        try {
            String host = new URL(url).getHost().toLowerCase(Locale.ROOT);
            return "console.volcengine.com".equals(host);
        } catch (Exception ex) {
            return false;
        }
    }

    private static String resolveDownloadFileName(String url, boolean isHttpLink) throws Exception {
        if (isHttpLink) {
            String name = SqlExportManager.getRealFileNameFromRedirect(url);
            if (name != null && !name.isEmpty()) {
                return name;
            }
            try {
                URL parsedUrl = new URL(url);
                String path = parsedUrl.getPath();
                int slash = path.lastIndexOf('/');
                if (slash >= 0 && slash < path.length() - 1) {
                    return path.substring(slash + 1);
                }
            } catch (Exception ignored) {
                log.warn("Non-fatal exception caught and ignored (fallback behavior unchanged)", ignored);
            }
            return "downloaded.file";
        }

        int slash = Math.max(url.lastIndexOf('/'), url.lastIndexOf('\\'));
        if (slash >= 0 && slash < url.length() - 1) {
            return url.substring(slash + 1);
        }
        return "downloaded.file";
    }

    public static Path getAbsPath(File file, String url) {
        Path resolved = MarkdownAstSupport.resolveLocalPath(file, url);
        return resolved != null ? resolved : Paths.get(url).toAbsolutePath().normalize();
    }




}
