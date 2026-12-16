# Reorderable (sh.calvin.reorderable:reorderable)

Compose 拖拽排序库，提供 `ReorderableColumn`、`ReorderableItem` 等组件。本项目用于标签引用排序、标签组内拖拽排序。

## 依赖坐标
```kotlin
// app/build.gradle.kts
implementation("sh.calvin.reorderable:reorderable:3.0.0")
```

## 核心用法（本项目实际使用）

### 1. ReferenceTagSortDialog.kt（标签引用排序对话框）
```kotlin
import sh.calvin.reorderable.ReorderableColumn
import sh.calvin.reorderable.ReorderableItem

ReorderableColumn(
    items = items,
    onMove = { from, to -> /* 更新顺序 */ }
) { item, reorderableScope ->
    ReorderableItem(
        scope = reorderableScope,
        dragHandle = true  // 拖拽手柄
    ) {
        // 列表项 UI
        Text(item.name)
    }
}
```

### 2. SwipeableTagItem.kt（可滑动标签项，支持拖拽）
```kotlin
import sh.calvin.reorderable.ReorderableCollectionItemScope

@Composable
fun SwipeableTagItem(
    reorderableScope: ReorderableCollectionItemScope? = null,
    ...
) {
    // 在 Item 内部用 reorderableScope 配合拖拽手柄
}
```

## 关键组件

| 组件 | 说明 |
|------|------|
| `ReorderableColumn` | 列表容器，管理拖拽状态与 onMove 回调 |
| `ReorderableItem` | 单项包裹，提供 `dragHandle`、`reorderableScope` |
| `ReorderableCollectionItemScope` | 拖拽作用域，供 Item 内部获取手势状态 |

## 关键回调
- `onMove(from: Int, to: Int)` — 拖拽完成，需按新顺序更新数据源

## 注意
- `ReorderableColumn` 内部用 `key(item)` 标识，数据项需稳定唯一
- 本项目在标签引用排序、标签组内排序两处使用
- 调用方需在 `onMove` 里完成持久化（如 `MenuOrderLogic.reorderOnDrop` → `MenuOrderRepository.save`）