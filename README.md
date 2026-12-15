![江大生活 · Jiangda Life，给江苏大学同学的校园应用](assets/promo/overview.jpg)

<p align="center">
  <a href="https://gitee.com/cainite/JiangdaLife/releases"><img src="assets/promo/download.svg" width="146" alt="国内下载 · Gitee"></a>&nbsp;<a href="https://github.com/Cainite07/JiangdaLife/releases/latest"><img src="assets/promo/releases.svg" width="146" alt="GitHub Releases"></a>
</p>
<p align="center">
  <a href="CHANGELOG.md">v1.5.9</a> · Android 8.0+ · ARM64 · <a href="https://github.com/Cainite07/JiangdaLife/issues">问题反馈</a>
</p>

**江大生活**是江苏大学学生维护的第三方 Android 应用。课表、校园卡、饮水机和宿舍电费都在这里。

## 在江大的一天

<p align="center">
  <img src="assets/promo/daily.jpg" width="410" alt="桌面上的下一节课和冷、热水出水按钮">
  <img src="assets/promo/bills.jpg" width="410" alt="月账单里的每日支出和分类占比">
</p>

<p align="center"><sub>桌面小组件与月账单 · 图中为演示数据</sub></p>

**早上看课表**　桌面上就能看到下一节课的时间和教室。下课后自动收起已结束的课程，点开还能看整周。

**课间接杯水**　扫码添加常用饮水机后，用桌面小组件选冷水或热水，接好了再点一下关水。

**午饭刷校园卡**　点首页余额出示付款码，右侧可直接充值。也可以设置成打开应用就亮码。

**回到宿舍**　查缴宿舍电费，或按洗浴分区查看使用码。吹风机的使用码也在这里。

**翻翻月账单**　点柱状图里的一天，看当天的流水。切到「全部月份」再选「饮食」，就能看历月餐费合计。

## 开始使用

从 [Gitee](https://gitee.com/cainite/JiangdaLife/releases) 或 [GitHub](https://github.com/Cainite07/JiangdaLife/releases/latest) 下载 `.apk` 安装。已安装旧版的同学可以直接覆盖更新，保留登录状态和本地数据。

首次打开可以跳过引导，随时在「我的 → 账号管理」登录需要的服务。

「我的 → 偏好设置」里还有五套主题色，都支持浅色、深色或跟随系统。

| 账号 | 可以使用的功能 |
| --- | --- |
| 学校账号 | 校园卡、宿舍电费、本科教务课表和考试查询 |
| 趣智校园 | 饮水机、吹风机使用码 |
| 趣智后勤热水 | 各分区的洗浴使用码和洗浴记录 |

<details>
<summary><b>怎么导入课表和考试安排？</b></summary>

在「课表 → 更多功能 → 教务同步」中按学校页面提示登录，核对学期和课程，点「确认导入」。导入后可以在本机编辑，也可以新建空白学期。

考试安排在同一菜单的「考试信息查询」里。选好学期，点「添加考试信息」或「更新考试信息」。同步后可以离线查考试时间和考场。

</details>

<details>
<summary><b>账单里包括哪些消费？</b></summary>

以校园卡流水为基础，补充饮水、吹风机和洗浴的独立扣款。同一订单只算一次，优先采用校园卡流水。充值和退款不计入支出。标为「待核实」的洗浴记录会保留明细，暂不计入合计。

账单先显示本机已有记录，再在后台补齐历史。同步期间，合计只包含已经同步的部分。下拉可以刷新当前月份，点「饮水」汇总行可以展开每笔记录。

</details>

## 参与项目

遇到问题或有想法，欢迎[提个 Issue](https://github.com/Cainite07/JiangdaLife/issues)。反馈故障时请带上应用版本、Android 版本和复现步骤，截图前记得遮住个人信息、付款码和使用码。

<details>
<summary><b>本地构建</b> · Kotlin / Jetpack Compose</summary>

准备 JDK 21 和 Android SDK 36，在项目根目录运行测试并构建调试版。

```bash
./gradlew testDebugUnitTest assembleDebug
```

界面采用 Material 3，网络请求使用 Retrofit 和 OkHttp，扫码使用 CameraX 和内置的 ML Kit 离线模型。签名、打包与发布步骤见[发布指南](docs/RELEASING.md)。

</details>

[MIT License](LICENSE)
