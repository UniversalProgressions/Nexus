# Work / Pool 迁移彩排记录

彩排对象是从真机 `3e30bd93` 只读拉取的 `nexus.db` 副本，不在设备上安装新 APK，也不写设备库。
原始副本保存在构建产物目录 `Nexus/build/work-pool-rehearsal/nexus-real.db`，不纳入版本控制。
彩排前把副本内的媒体路径重写到本机临时库根，模拟完整迁移与 sidecar 写入。

## 起点

| 项 | 值 |
|---|---:|
| SQLite `user_version` | 9 |
| `PRAGMA integrity_check` | ok |
| Work | 5326 |
| Asset | 6000 |
| `work_asset` 行 | 6000 |
| 多成员 Work | 13（7 个 nhentai gallery + 6 个多页 Pixiv） |
| 单图 Work 目标 | 5313 |
| Asset 被多个 Work 引用 | 0 |
| Pixiv 缺少 `page_count` | 0 |
| `work_edge` | 1333 |

## 结果

测试入口：`core/importer/.../layout/MigrationRehearsalTest.kt`。设置
`NEXUS_REHEARSAL_DB`、`NEXUS_REHEARSAL_LIBRARY`（可选 `NEXUS_REHEARSAL_REPORT`）后运行：

```powershell
.\gradlew.bat :core:importer:test --tests "*MigrationRehearsalTest"
```

彩排依次执行生产入口：SQLDelight v9 → v11 迁移 → `WorkPoolShadowMigrationGate.runIfNeeded`
→ `WorkPoolShadowMigrationGate.runFinalizationIfNeeded`（最终化校验 → 运行时回填
`work_asset(work_id)` / `work_asset(asset_id)` 唯一索引 → 写完成标记）。

```text
user_version after: 11
plan_applicable=true
plan_works=5313
plan_pools=13
plan_blockers=0
applied_pools=13
pool_sidecars=13
work_sidecars=5313
sidecar_errors=0
work_sidecar_errors=0
finalizer_ready=true
removed_works=13
merged_taggings=219
verified=true
gate_finalized=true
```

最终化后统计：

```text
work=5313
asset=6000
work_asset=5313
work_source=5313
pool=13
pool_member=687
orphan work_asset=0
orphan work_source=0
works without members=0
meta: work_pool_shadow_migration_v1=done, work_pool_finalization_v1=done
work_asset unique indexes: work_asset_one_work, work_asset_one_asset
```

第一次彩排在创建最终唯一索引时发现：SQLite 级联删除未生效时，删除旧 Work 会留下
`work_asset` 和 `work_source` 孤儿行。`WorkAssetFinalizer` 已改为显式删除全部 Work 子表，
并新增关闭外键时的回归测试。

## 尚未在真机执行

- 当前只是副本彩排；新 APK 未安装到设备；
- `WorkAssetFinalizer` 已接入应用启动后台迁移的第二阶段，但尚未在真机验证；
- 最终唯一索引采用最终化通过后的运行时回填（不改 SQLDelight schema 版本），
  需要在真机安装后做一次最终验证。
