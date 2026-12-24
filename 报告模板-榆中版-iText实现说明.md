# 个人报告「榆中县第一人民医院」版式 —— iText 实现说明

实现日期：2026-12-22　后端：hms-admin-api（iText 7.2.5 / JDK17）

## 一、这次做了什么

把客户提供的《榆中县第一人民医院报告》PDF 版式（14 页样本）落成后端 iText 模板，作为**个人报告的默认出单版式**；出单时不再只有项目名，而是把登记信息、科室结果、参考值、单位、异常标记、总检结论、总检诊断建议全部打进 PDF。

新增模板 key：`PERSONAL_REPORT_YZ`（中文名「个人报告-榆中版」，数字码 9）。
`GET /admin/v2/report1/pdf?no=体检号` 已切到该版式；`/preview` 的总检结论改为读真实数据，不再固定「暂无总检结论」。

## 二、版式与代码的对应关系

| 客户样张 | 系统里怎么实现 |
| --- | --- |
| 封面：圆徽 + 院名 + 「健康检查报告」 + 条码 + 下划线字段 | `YuzhongReportPdfRenderer#cover`：Java2D 现场画圆徽 PNG（青环 + 红十字 + 1945），Code128 打体检号，字段用「标签 + 下划线单元格」两列表格；姓名按样张脱敏（首字 + `*`） |
| 正文页眉：小圆徽 + 院名 + 青色横线；页脚青条「美好人生 健康相伴」+ 体检号/姓名/日期 + 第 X 页 共 Y 页 | `Decorator`（挂在 `PdfDocumentEvent.END_PAGE`，封面跳过）。页数未知 → 先渲染一遍量页数，再带总页数重渲；页脚三段按实际字宽排布，避免互相压字 |
| 一、基础信息（姓名/性别/电话、年龄/证件号、住址、一寸照片） | `basicInfo`：5 列表格，末列 `rowspan=3` 放照片位，无照片画「照 片」占位框；住址与工作单位整行下划线 |
| 二、本次体检汇总（按组合编号 + 异常小结） | `summaries`：按科室输出，有异常写「项目 值 单位↑」，无异常写「××未见异常」；数据里 `combo_name` 为空，暂时按科室分组，等组合名回填即自动变组合级 |
| 三、健康建议（编号 +【诊断名】+ 建议正文 + 总检医生签字） | `advice`：取 `general_check_diagnosis` 的 `diag_name/suggestion`；建议不足 3 条时补一条「健康生活方式」，避免整页空白；诊断缺失时按异常项兜底生成 |
| 四、检查结果（按科室分节；非检验类 4 列双栏、检验类 项目/结果/参考值/单位；异常行粉底；节尾小结/日期/医生） | `results`：科室名含「检验/实验室/病理」或过半行带参考区间 → 检验类四列；其余双栏「先左列后右列」配对；任一侧异常整行粉底；节尾「小结 / 检查日期 / 医生」，≤10 行的小节 `keepTogether` |
| 五、总检结论（客户样张没有，系统需要） | `conclusion`：读 `general_check_record.conclusion`，缺失时按异常条数兜底，附总检医生与报告日期 |

数据装配集中在 `PersonalReportDataService`（人员、结果、汇总、建议、结论），渲染器不碰数据库，后续换版式或做预览可直接复用。

## 三、可配置项（系统参数）

| 参数键 | 当前值 | 作用 |
| --- | --- | --- |
| `print.center.name` | 参数中心已维护的医院名称 | 封面院名与正文页眉统一读这一个参数，改参数立即生效；名称过长时封面字号自动缩小（23→13pt） |
| `print.report.slogan` | 美好人生 健康相伴 | 页脚青条左侧标语 |

报告不再单独维护抬头：原来计划新增的 `print.report.hospital` 已去掉，直接复用体检中心名称，机构内置参数、导检单抬头与报告抬头保持同一口径。

生效范围说明：`SysParamService` 按机构取值，`PdfTemplateService` 用默认机构 `1000000000000000001` 读取，当前该机构下 `print.center.name` = 「泗县人民医院健康体检中心」；把参数改成「榆中县第一人民医院」后重出报告即变，无需重启。

## 四、与客户样张的差异（需要确认）

1. **新增「五、总检结论」**：样张只有汇总与建议，没有独立结论段；系统总检有结论字段，不输出等于丢数据，因此加上，并在报告末尾保留总检医生签字与报告日期。
2. **封面姓名脱敏**：照样张做法（`Q*****`），正文首页仍显示全名。若客户要求封面也全名，改 `maskName` 一行即可。
3. **抬头跟随参数**：报告抬头不再写死「榆中县第一人民医院」，读 `print.center.name`；当前参数值是「泗县人民医院健康体检中心」，所以样张 PDF 上显示的是该名称，改参数即切回榆中。
3. **检查结果按科室分组**：`dept_result_record.combo_name` 现在全空，无法按组合分节；组合名回填后 `sectionTitle` 自动改用组合名。
4. **参考区间仍缺**：`pe_exam_item` 1542 项里只有 10 项有 `ref_range`，检验类报告的「参考值」列大面积为空——这是数据缺口，不是版式问题，需要补主数据。
5. **异常判定**：暂时按 `dept_result_record.abnormal` / `positive_flag` 着色与加箭头；数值型加 ↑，影像描述类长文本不加箭头。

## 五、验证

- 编译：`mvn -o -pl hms-admin-api -am package -DskipTests`（JAVA_HOME 指向 JDK17）。
- 出单：`GET /admin/v2/report1/pdf?no=TJ202612220001`，8 页 / 约 92KB；`TJ202612220002` 同样 8 页，长文本影像结果正常换行。
- 样本 PDF：`qa-results/ten-person-exam-flow/pdf/YZ-TJ202612220001.pdf`、`YZ-TJ202612220002.pdf`。
- 逐页截图：`qa-results/ten-person-exam-flow/evidence/yz/y1..y8.png`。
- 内联预览：`GET /admin/v2/report1/pdf?inline=true&no=...` 返回 `Content-Type: application/pdf` + `Content-Disposition: inline`，不带 `inline` 仍为 `attachment`（下载）。

## 六、发放报告1「预览」按钮（前后端已打通）

「发放报告1」页面在 Vue 里只是 iframe 壳（`src/views/report/ReportDispatch1.vue` → `public/prototypes/report1.html`），所以预览能力落在原型页。

- 后端：`/admin/v2/report1/pdf` 增加 `inline` 参数（默认 `false`），`inline=true` 时 `ContentDisposition.inline()` 并加 `Cache-Control: no-store`，供浏览器内嵌渲染；下载路径复用同一接口、同一份 PDF。
- 前端：新增预览弹层 `#pdfMask`（遮罩 + 90vh 弹窗 + 铺满 iframe + 生成中提示 + 底部「下载 PDF / 关闭」），`openPdfPreview(no)` 用带 Bearer token 的 `authFetch` 取 blob → `URL.createObjectURL` → 赋给 iframe（`#toolbar=1&view=FitH`），关闭时 `revokeObjectURL`；支持点 ×、点遮罩、Esc 关闭。
- 两个入口：工具栏「预览」（需先勾选，未勾选提示「请先勾选需要预览的报告」，同时刷新右侧项目明细）与表格行内「预览」（按行直接预览该体检号）。
- 预览内容与「下载 PDF」完全同源：都是按库内真实数据、走模板 `个人报告-榆中版` 现生成，不是静态样例。

## 七、改动文件

- 新增 `hms-admin-api/src/main/java/com/hms/admin/service/report/YuzhongReportPdfRenderer.java`
- 新增 `hms-admin-api/src/main/java/com/hms/admin/service/report/PersonalReportDataService.java`
- 改 `hms-admin-api/src/main/java/com/hms/admin/service/PdfTemplateService.java`（注册模板 9、委托渲染）
- 改 `hms-admin-api/src/main/java/com/hms/admin/controller/ReportDispatch1Controller.java`（`/pdf` 用新装配器与版式，`/preview` 结论取真实值）
- 改 `hms-service/src/main/java/com/hms/service/v2/SysParamService.java`（新增 report.slogan 参数；院名复用 print.center.name）
- 改 `hms-frontend/hms-admin-web/public/prototypes/report1.html`（报告预览弹层、工具栏与行内「预览」接线）

## 八、下一步（其他形态）

- 积木报表（JimuReport）版：同一份 `PersonalReportDataService` 输出可直接作为数据集，版式在报表设计器里拖。
- HTML 预览版：前端报告预览按同一结构渲染，字段与本节表格一一对应。
