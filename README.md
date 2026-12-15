![江大生活 · Jiangda Life](assets/promo/hero.png)

<p align="center">
  <a href="https://gitee.com/cainite/JiangdaLife/releases"><img src="assets/promo/download.svg" width="146" alt="国内下载 · Gitee"></a>&nbsp;<a href="https://github.com/Cainite07/JiangdaLife/releases/latest"><img src="assets/promo/releases.svg" width="146" alt="GitHub Releases"></a>
</p>
<p align="center">
  <a href="CHANGELOG.md">v1.5.9</a> · Android 8.0+ · ARM64 · <a href="https://github.com/Cainite07/JiangdaLife/issues">反馈与建议</a>
</p>

**江大生活（Jiangda Life）** 是由江苏大学学生开发和维护的第三方 Android 应用，将校园一卡通、本科教务、趣智校园和趣智后勤热水的常用服务整合在一起。

校园卡付款码、充值和宿舍电费从首页直达，课表按周展开，账单按月整理。把「今日课表」和「饮水机」添加到手机桌面，不必打开应用，就能查看下一节课的时间和教室，或控制常用饮水机出水。

## 校园卡与日常服务

<p align="center">
  <img src="assets/promo/home.png" width="32%" alt="首页的校园卡余额、充值入口和常用饮水机">
  <img src="assets/promo/payment.png" width="32%" alt="校园付款码与亮屏设置，付款码已隐藏">
  <img src="assets/promo/codes.png" width="32%" alt="洗浴和吹风机使用码，数字已隐藏">
</p>

### 校园卡

点首页的余额卡片即可出示付款码，右侧的「充值」按钮直达充值页。余额显示在付款码下方，下拉可同时刷新两者。经常出示付款码的同学还可以开启「启动时打开付款码」和「出示时提亮并保持亮屏」。

通过微信支付完成充值后，回到应用即可查看原订单的处理结果。学校确认到账后，应用会自动返回首页并更新余额。

### 饮水、用电与洗浴

- **饮水机**　扫码使用过的设备可以留在首页，长按拖动排序，左滑移除。桌面小组件支持冷水、热水和关水。即使用饮水机上的实体键停止出水，小组件也会自动核对状态。
- **宿舍电费**　按校区选择楼栋和房间，之后再打开会优先查询常用宿舍。充值前可以在同一页核对宿舍、金额和对应电量。
- **洗浴与吹风机**　在「使用码」页按分区查看、修改洗浴码，或为吹风机更换新码。两个使用码可以分别启用或关闭。

## 课表与考试

<p align="center">
  <img src="assets/promo/timetable.png" width="32%" alt="一周课表与学期、教学周切换">
  <img src="assets/promo/exams.png" width="32%" alt="按学期查询考试时间和考场">
  <img src="assets/promo/widgets.png" width="32%" alt="今日课表和饮水机桌面小组件">
</p>

在周课表中可以切换学期、翻看其他教学周，也可以点「本周」回到当前安排。桌面上的「今日课表」会在下课后自动收起已结束的课程。缩小组件看下一节课，展开查看当天的课程列表，点开即可回到完整周课表。

### 导入与编辑课程

在「课表 → 更多功能 → 教务同步」中通过学校 WebVPN 登录本科教务。同步完成后，先核对学期和待导入课程，再点「确认导入」。

导入后的课程可以在本机修改。临时调课、自选课或其他安排，可以用右上角的「＋」手动补充。也可以新建空白学期，自己排一张课表。

### 查询考试安排

在「课表 → 更多功能 → 考试信息查询」中选择学期，点「添加考试信息」或「更新考试信息」。应用会沿用当前的教务登录状态。如遇学校验证，验证通过后会自动继续查询。

考试时间、考场和座位按教务系统公布的信息显示。同步结果保存在本机，离线也能查看。

## 生活账单

<p align="center">
  <img src="assets/promo/month.png" width="32%" alt="月报里的每日支出、分类占比和生活小记">
  <img src="assets/promo/detail.png" width="32%" alt="按日期排列的校园卡与设备消费流水">
  <img src="assets/promo/history.png" width="32%" alt="全部月份的饮食支出与明细">
</p>

**月度概览**　月报展示支出总额、消费笔数、每天的支出和各类消费占比。点选柱状图中的某一天，下方就会列出当天的流水。点右上角「校园卡」，可以查看余额、切换卡片或充值。

**分类与流水**　账单可按饮食、洗澡、吹风、饮水、充值和其他分类筛选。切到「全部月份」后，同一筛选项会汇总跨月支出，方便查看历月餐费或洗浴开销。同一天的饮水记录合并在一行，点开可逐笔查看。

**生活小记**　月报会从流水中整理一些日常细节，例如平均每笔餐费、最常去的食堂。小记在本机生成，内容随当月记录变化。

<details>
<summary><b>账单如何合并、统计和同步？</b></summary>

- **合并记录**　以校园卡流水为基础，补充饮水、吹风机和洗浴的独立扣款。同一订单优先保留校园卡流水，避免重复计算。钱包充值和退款不作为消费支出。
- **待核实**　如果洗浴扣款来源还不明确，或校园卡扣款暂时没有匹配到流水，记录会标注「待核实」。明细仍可查看，暂不计入支出合计和月报。
- **本机缓存**　打开账单时先显示已有记录，历史数据在后台按月补齐。已完成的月份会加密保存在本机，中途退出后可以接着同步。同步期间，合计只反映已同步的部分。
- **刷新**　本月账单距上次同步超过 5 分钟后，再次进入页面会自动更新。需要立即核对一笔消费时，也可以下拉刷新当前月份。

</details>

## 账号与外观

<p align="center">
  <img src="assets/promo/guide.png" width="32%" alt="首次启动时的账号引导">
  <img src="assets/promo/settings.png" width="32%" alt="账号管理、外观与偏好设置">
  <img src="assets/promo/night.png" width="32%" alt="麦笺主题下的深色首页">
</p>

首次启动时，可以只登录自己需要的服务，也可以选择「稍后登录」。之后在「我的 → 账号管理」里补充账号、查看登录状态或重新验证。

| 账号 | 对应服务 |
| --- | --- |
| 学校账号 | 校园卡（付款码、余额、充值、账单）、宿舍电费、本科教务课表与考试查询 |
| 趣智校园 | 饮水机、吹风机使用码和相应的消费记录 |
| 趣智后勤热水 | 各分区的洗浴使用码和洗浴记录 |

在「我的 → 偏好设置」中可以调整外观、启动引导和触感反馈。**苔庭、麦笺、雾屿、晚樱、栗墨** 五套主题各有浅色和深色两种外观，也可以跟随系统切换。

<sub>以上配图按应用界面绘制，课程、考场、余额和账单均为演示数据。付款码及使用码已隐藏。</sub>

## 下载与更新

国内可从 [Gitee 发行版](https://gitee.com/cainite/JiangdaLife/releases) 下载，也可以使用 [GitHub Releases](https://github.com/Cainite07/JiangdaLife/releases/latest)。两个渠道提供相同的 APK 和 SHA-256 校验文件。

正式版适用于 Android 8.0 及以上的 ARM64 设备。更新时直接覆盖安装即可保留登录状态和本地数据。应用启动时会自动检查更新，也可以在「我的 → 检查更新」中手动查看。

[查看各版本更新记录](CHANGELOG.md)

## 开发与反馈

项目使用 Kotlin、Jetpack Compose 和 Material 3，网络请求基于 Retrofit 与 OkHttp，扫码使用 CameraX 和内置的 ML Kit 离线模型。

准备 JDK 21 和 Android SDK 36，在项目根目录运行单元测试并构建调试版。

```bash
./gradlew testDebugUnitTest assembleDebug
```

遇到问题或有功能建议，欢迎[提交 Issue](https://github.com/Cainite07/JiangdaLife/issues)。反馈故障时，请附上应用版本、Android 版本、复现步骤和错误提示。上传截图前，请遮住个人信息、付款码和使用码。

[构建与发布指南](docs/RELEASING.md) · [MIT License](LICENSE)
