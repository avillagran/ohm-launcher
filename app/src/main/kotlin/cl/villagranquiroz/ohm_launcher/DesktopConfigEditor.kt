package cl.villagranquiroz.ohm_launcher

import org.json.JSONObject

object DesktopConfigEditor {
    fun appendEdgeBox(source: String, name: String, edge: EdgePosition): String {
        val root = JSONObject(source)
        val boxes = root.optJSONArray("edgeBoxes") ?: org.json.JSONArray().also { root.put("edgeBoxes", it) }
        val usedIds = (0 until boxes.length()).mapNotNull(boxes::optJSONObject).map { it.optString("id") }.toSet()
        var number = boxes.length() + 1
        while ("box-$number" in usedIds) number++
        boxes.put(
            JSONObject()
                .put("id", "box-$number")
                .put("name", name.trim().ifBlank { "Caja $number" })
                .put("edge", edge.jsonName)
                .put("direction", if (edge == EdgePosition.LEFT || edge == EdgePosition.RIGHT) "vertical" else "horizontal")
                .put("visible", true)
                .put("showTitle", true)
                .put("compact", false)
                .put("showExpandButton", true)
                .put("color", "#66E0FF")
                .put("items", org.json.JSONArray()),
        )
        return root.toString(2)
    }

    fun insertDesktop(source: String, insertIndex: Int, templateIndex: Int): String {
        val root = JSONObject(source)
        val desktops = root.getJSONArray("desktops")
        require(templateIndex in 0 until desktops.length()) { "template desktop index out of range" }
        val insertion = insertIndex.coerceIn(0, desktops.length())
        val template = desktops.getJSONObject(templateIndex)
        val widgets = template.optJSONArray("widgets")?.let { org.json.JSONArray(it.toString()) }
            ?: org.json.JSONArray()
        val created = JSONObject()
            .put("name", "Escritorio ${desktops.length() + 1}")
            .put("widgets", widgets)
        val reordered = MutableList<Any?>(desktops.length()) { desktops.get(it) }
        reordered.add(insertion, created)
        root.put("desktops", org.json.JSONArray(reordered))
        return root.toString(2)
    }

    fun deleteDesktop(source: String, desktopIndex: Int): String {
        val root = JSONObject(source)
        val desktops = root.getJSONArray("desktops")
        require(desktops.length() > 1) { "cannot delete the final desktop" }
        require(desktopIndex in 0 until desktops.length()) { "desktop index out of range" }
        desktops.remove(desktopIndex)
        return root.toString(2)
    }

    fun moveEdgeBox(source: String, id: String, edge: EdgePosition, targetIndex: Int? = null): String {
        val root = JSONObject(source)
        val boxes = root.optJSONArray("edgeBoxes") ?: error("edgeBoxes is missing")
        val boxList = (0 until boxes.length()).mapNotNull(boxes::optJSONObject).toMutableList()
        val box = boxList.firstOrNull { it.optString("id") == id }
            ?: error("edge box not found: $id")
        box.put("edge", edge.jsonName)
        box.put(
            "direction",
            if (edge == EdgePosition.LEFT || edge == EdgePosition.RIGHT) "vertical" else "horizontal",
        )
        if (targetIndex != null) {
            boxList.remove(box)
            val targetBoxes = boxList.filter { it.optString("edge") == edge.jsonName }
            val insertion = targetIndex.coerceIn(0, targetBoxes.size)
            val globalIndex = targetBoxes.getOrNull(insertion)?.let(boxList::indexOf)
                ?: targetBoxes.lastOrNull()?.let { boxList.indexOf(it) + 1 }
                ?: boxList.size
            boxList.add(globalIndex.coerceIn(0, boxList.size), box)
            root.put("edgeBoxes", org.json.JSONArray(boxList))
        }
        return root.toString(2)
    }

    fun appendEdgeBoxApp(source: String, id: String, app: InstalledApp): String =
        appendEdgeBoxApps(source, id, listOf(app))

    fun appendEdgeBoxApps(source: String, id: String, apps: List<InstalledApp>): String {
        val root = JSONObject(source)
        val boxes = root.optJSONArray("edgeBoxes") ?: error("edgeBoxes is missing")
        val box = (0 until boxes.length())
            .mapNotNull(boxes::optJSONObject)
            .firstOrNull { it.optString("id") == id }
            ?: error("edge box not found: $id")
        val items = box.optJSONArray("items") ?: org.json.JSONArray().also { box.put("items", it) }
        val existing = (0 until items.length())
            .mapNotNull(items::optJSONObject)
            .filter { it.optString("type") == "app" }
            .mapTo(mutableSetOf()) {
                "${it.optString("package")}/${it.optString("activity")}"
            }
        apps.forEach { app ->
            val key = "${app.packageName}/${app.activityName}"
            if (!existing.add(key)) return@forEach
            items.put(
                JSONObject()
                    .put("type", "app")
                    .put("package", app.packageName)
                    .put("activity", app.activityName)
                    .put("label", app.label),
            )
        }
        return root.toString(2)
    }

    fun moveEdgeBoxItem(
        source: String,
        sourceBoxId: String,
        sourceIndex: Int,
        targetBoxId: String,
        targetIndex: Int,
    ): String {
        val root = JSONObject(source)
        val boxes = root.optJSONArray("edgeBoxes") ?: error("edgeBoxes is missing")
        fun box(id: String): JSONObject = (0 until boxes.length())
            .mapNotNull(boxes::optJSONObject)
            .firstOrNull { it.optString("id") == id }
            ?: error("edge box not found: $id")

        val sourceBox = box(sourceBoxId)
        val targetBox = box(targetBoxId)
        val sourceItems = sourceBox.optJSONArray("items") ?: error("source items are missing")
        require(sourceIndex in 0 until sourceItems.length()) { "source item index out of range" }
        val sourceList = MutableList<Any?>(sourceItems.length()) { sourceItems.get(it) }
        val moved = sourceList.removeAt(sourceIndex)
        if (sourceBox === targetBox) {
            val insertion = (if (targetIndex > sourceIndex) targetIndex - 1 else targetIndex)
                .coerceIn(0, sourceList.size)
            sourceList.add(insertion, moved)
            sourceBox.put("items", org.json.JSONArray(sourceList))
        } else {
            val targetItems = targetBox.optJSONArray("items") ?: org.json.JSONArray()
            val targetList = MutableList<Any?>(targetItems.length()) { targetItems.get(it) }
            targetList.add(targetIndex.coerceIn(0, targetList.size), moved)
            sourceBox.put("items", org.json.JSONArray(sourceList))
            targetBox.put("items", org.json.JSONArray(targetList))
        }
        return root.toString(2)
    }

    fun moveEdgeBoxItemByKey(
        source: String,
        sourceBoxId: String,
        itemKey: String,
        targetBoxId: String,
        targetIndex: Int,
    ): String {
        val root = JSONObject(source)
        val boxes = root.optJSONArray("edgeBoxes") ?: error("edgeBoxes is missing")
        val sourceBox = (0 until boxes.length())
            .mapNotNull(boxes::optJSONObject)
            .firstOrNull { it.optString("id") == sourceBoxId }
            ?: return source
        val items = sourceBox.optJSONArray("items") ?: return source
        val currentIndex = (0 until items.length()).firstOrNull { index ->
            items.optJSONObject(index)?.let(EdgeItemConfig::parse)?.dragKey() == itemKey
        } ?: return source
        return moveEdgeBoxItem(source, sourceBoxId, currentIndex, targetBoxId, targetIndex)
    }

    fun removeEdgeBoxItem(source: String, boxId: String, itemIndex: Int): String {
        val root = JSONObject(source)
        val boxes = root.optJSONArray("edgeBoxes") ?: error("edgeBoxes is missing")
        val box = (0 until boxes.length())
            .mapNotNull(boxes::optJSONObject)
            .firstOrNull { it.optString("id") == boxId }
            ?: error("edge box not found: $boxId")
        val items = box.optJSONArray("items") ?: error("items are missing")
        require(itemIndex in 0 until items.length()) { "item index out of range" }
        items.remove(itemIndex)
        return root.toString(2)
    }

    fun appendOmarchyNotifyWidget(source: String, desktopIndex: Int): String {
        val root = JSONObject(source)
        val widgets = widgetsAt(root, desktopIndex)
        val exists = (0 until widgets.length())
            .mapNotNull(widgets::optJSONObject)
            .any { it.optString("type") == "omarchy_notify" }
        if (!exists) {
            widgets.put(
                JSONObject()
                    .put("type", "omarchy_notify")
                    .put("w", 6)
                    .put("h", 3)
                    .put("span", 6)
                    .put("maxMessages", 5),
            )
        }
        return root.toString(2)
    }

    fun appendHerdrWidget(source: String, desktopIndex: Int): String {
        val root = JSONObject(source)
        val widgets = widgetsAt(root, desktopIndex)
        if ((0 until widgets.length()).none { widgets.optJSONObject(it)?.optString("type") == "herdr" }) {
            widgets.put(JSONObject().put("type", "herdr").put("w", 1).put("h", 1).put("span", 1))
        }
        return root.toString(2)
    }

    fun appendWidget(source: String, desktopIndex: Int, widget: JSONObject): String {
        val root = JSONObject(source)
        widgetsAt(root, desktopIndex).put(JSONObject(widget.toString()))
        return root.toString(2)
    }

    /** Appends [widget] in the first non-overlapping spot on [desktopIndex], falling back to its coords if full. */
    fun appendWidgetInFreeSpot(source: String, desktopIndex: Int, widget: JSONObject): String {
        val root = JSONObject(source)
        val widgets = widgetsAt(root, desktopIndex)
        val desktop = DesktopConfig.parse(root.getJSONArray("desktops").getJSONObject(desktopIndex), desktopIndex)
        val copy = JSONObject(widget.toString())
        val desiredW = (if (copy.has("w")) copy.optInt("w", 4) else copy.optInt("span", 4)).coerceIn(1, desktop.gridColumns)
        val desiredH = copy.optInt("h", 1).coerceIn(1, desktop.gridRows)
        val occupied = desktop.widgets.map { WidgetGridRect(it.x, it.y, it.width, it.height) }
        WidgetGridCollision.firstFreeRect(desiredW, desiredH, occupied, desktop.gridColumns, desktop.gridRows)?.let { free ->
            copy.put("x", free.x).put("y", free.y).put("w", free.width).put("h", free.height)
        }
        widgets.put(copy)
        return root.toString(2)
    }

    /** Add a packaged OWL tile without replacing or overlapping existing desktop widgets. */
    fun appendOwlWidget(source: String, desktopIndex: Int, id: String, noSpaceMessage: String): String {
        OwlWidgetCatalog.assetPath(id)
        return appendOwlWidget(source, desktopIndex, OwlWidgetStore.Entry(id, id,
            if (id == "clock") 10 to 3 else 8 to 2, 6 to 2), noSpaceMessage)
    }

    /** Imported and bundled sources use the dimensions declared by their compiled program. */
    internal fun appendOwlWidget(source: String, desktopIndex: Int, entry: OwlWidgetStore.Entry, noSpaceMessage: String): String {
        require(entry.id in OwlWidgetCatalog.ids || OwlWidgetStore.validId(entry.id)) { "Identificador OWL inválido" }
        val root = JSONObject(source)
        val widgets = widgetsAt(root, desktopIndex)
        val desktop = DesktopConfig.parse(root.getJSONArray("desktops").getJSONObject(desktopIndex), desktopIndex)
        val columns = desktop.gridColumns
        val rows = desktop.gridRows
        val minWidth = entry.minSize.first.coerceAtLeast(1)
        val minHeight = entry.minSize.second.coerceAtLeast(1)
        check(columns >= minWidth && rows >= minHeight) { noSpaceMessage }
        val width = (entry.size?.first ?: minWidth).coerceAtLeast(minWidth).coerceAtMost(columns)
        val height = (entry.size?.second ?: minHeight).coerceAtLeast(minHeight).coerceAtMost(rows)
        val occupied = Array(rows) { BooleanArray(columns) }
        for (widget in desktop.widgets) {
            val left = widget.x.coerceIn(0, columns - 1)
            val top = widget.y.coerceIn(0, rows - 1)
            val right = (left.toLong() + widget.width).coerceAtMost(columns.toLong()).toInt()
            val bottom = (top.toLong() + widget.height).coerceAtMost(rows.toLong()).toInt()
            for (y in top until bottom) for (x in left until right) occupied[y][x] = true
        }
        val position = (0..rows - height).asSequence().flatMap { y ->
            (0..columns - width).asSequence().map { x -> x to y }
        }.firstOrNull { (x, y) ->
            (y until y + height).all { row -> (x until x + width).none { column -> occupied[row][column] } }
        } ?: error(noSpaceMessage)
        widgets.put(JSONObject().put("type", "owl_widget").put("widgetId", entry.id)
            .put("x", position.first).put("y", position.second).put("w", width).put("h", height))
        return root.toString(2)
    }

    fun removeWidget(source: String, desktopIndex: Int, widgetIndex: Int): String {
        val root = JSONObject(source)
        val widgets = widgetsAt(root, desktopIndex)
        require(widgetIndex in 0 until widgets.length()) { "widget index out of range" }
        widgets.remove(widgetIndex)
        return root.toString(2)
    }

    fun reorderWidget(source: String, desktopIndex: Int, fromIndex: Int, toIndex: Int): String {
        val root = JSONObject(source)
        val widgets = widgetsAt(root, desktopIndex)
        require(fromIndex in 0 until widgets.length()) { "widget index out of range" }
        require(toIndex in 0 until widgets.length()) { "destination index out of range" }
        val reordered = MutableList<Any?>(widgets.length()) { widgets.get(it) }
        val widget = reordered.removeAt(fromIndex)
        reordered.add(toIndex, widget)
        val desktop = root.getJSONArray("desktops").getJSONObject(desktopIndex)
        desktop.put("widgets", org.json.JSONArray(reordered))
        return root.toString(2)
    }

    fun resizeWidgetSpan(source: String, desktopIndex: Int, widgetIndex: Int, delta: Int): String {
        val root = JSONObject(source)
        val widgets = widgetsAt(root, desktopIndex)
        require(widgetIndex in 0 until widgets.length()) { "widget index out of range" }
        val widget = widgets.getJSONObject(widgetIndex)
        widget.put("span", (widget.optInt("span", 1) + delta).coerceIn(1, 4))
        return root.toString(2)
    }

    fun moveWidget(source: String, desktopIndex: Int, widgetIndex: Int, x: Int, y: Int): String {
        require(x >= 0 && y >= 0) { "widget coordinates must not be negative" }
        val root = JSONObject(source)
        val widgets = widgetsAt(root, desktopIndex)
        require(widgetIndex in 0 until widgets.length()) { "widget index out of range" }
        widgets.getJSONObject(widgetIndex).apply {
            put("x", x)
            put("y", y)
        }
        return root.toString(2)
    }

    fun setWidgetGeometry(
        source: String,
        desktopIndex: Int,
        widgetIndex: Int,
        x: Int,
        y: Int,
        width: Int,
        height: Int,
    ): String {
        require(x >= 0 && y >= 0) { "widget coordinates must not be negative" }
        require(width >= 1 && height >= 1) { "widget dimensions must be positive" }
        val root = JSONObject(source)
        val widgets = widgetsAt(root, desktopIndex)
        require(widgetIndex in 0 until widgets.length()) { "widget index out of range" }
        widgets.getJSONObject(widgetIndex).apply {
            put("x", x)
            put("y", y)
            put("w", width)
            put("h", height)
        }
        return root.toString(2)
    }

    internal fun applyWidgetLayout(
        source: String,
        desktopIndex: Int,
        updates: Map<Int, WidgetGridRect>,
    ): String {
        if (updates.isEmpty()) return source
        val root = JSONObject(source)
        val widgets = widgetsAt(root, desktopIndex)
        for ((index, rect) in updates) {
            require(index in 0 until widgets.length()) { "widget index out of range" }
            require(rect.x >= 0 && rect.y >= 0) { "widget coordinates must not be negative" }
            require(rect.width >= 1 && rect.height >= 1) { "widget dimensions must be positive" }
            widgets.getJSONObject(index).apply {
                put("x", rect.x)
                put("y", rect.y)
                put("w", rect.width)
                put("h", rect.height)
            }
        }
        return root.toString(2)
    }

    fun updateTtfx(source: String, desktopIndex: Int, settings: TtfxConfig): String {
        val root = JSONObject(source)
        val desktops = root.getJSONArray("desktops")
        require(desktopIndex in 0 until desktops.length()) { "desktop index out of range" }
        desktops.getJSONObject(desktopIndex).apply {
            put("ttfxBackground", settings.enabled)
            put("ttfxEffect", settings.effect)
            put("ttfxText", settings.text)
            put("ttfxTextSize", settings.textSize)
            put("ttfxTextX", settings.textX)
            put("ttfxTextY", settings.textY)
            put("ttfxAudio", settings.audio)
            put("ttfxIntensity", settings.intensity)
            put("ttfxSpeed", settings.speed)
            put("ttfxResolution", settings.resolution)
            put("ttfxReactivity", settings.reactivity)
            put("ttfxControlsVisible", settings.controlsVisible)
        }
        return root.toString(2)
    }

    private fun widgetsAt(root: JSONObject, desktopIndex: Int): org.json.JSONArray {
        val desktops = root.getJSONArray("desktops")
        require(desktopIndex in 0 until desktops.length()) { "desktop index out of range" }
        val desktop = desktops.getJSONObject(desktopIndex)
        return desktop.optJSONArray("widgets") ?: org.json.JSONArray().also { desktop.put("widgets", it) }
    }
}
