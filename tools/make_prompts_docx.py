#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""生成「食光」8 个滤镜的图片提示词 Word 文档。"""

import os
from docx import Document
from docx.enum.table import WD_TABLE_ALIGNMENT
from docx.enum.text import WD_ALIGN_PARAGRAPH
from docx.oxml import OxmlElement
from docx.oxml.ns import qn
from docx.shared import Cm, Pt, RGBColor

CN_FONT = "微软雅黑"

PRESETS = [
    ("酱色", "preset_braise", "红烧肉 · 卤味 · 酱鸭",
     "手机放平，0°，酱色自己沉下去",
     "一盘红烧肉，五六块方形五花肉，肥瘦相间，酱色深红发暗，表面挂着浓稠的汤汁，"
     "不泛油光，边缘有几处深褐焦痕。几片姜和一颗八角散在旁边。白瓷盘。"
     "画面整体偏暖、饱和略高、四角压暗，像已经调过色的样子。"),
    ("焦糖", "preset_caramel", "烤鸡翅 · 蛋挞 · 可颂",
     "斜 45°，看得到焦的那一面",
     "四五只烤鸡中翅排在深色烤盘上。每只只取中间那一节，短粗、两端圆钝，不带翼尖，"
     "也不要连成弯月形的整翅。表皮是焦糖色，带零星小焦斑和细小起泡，哑光不反光。"
     "烤盘干净，只有少量油渍。"
     "画面整体暖、对比强、暗部压深、暗角明显，像烤过的调子。"),
    ("锅香", "preset_wok", "青椒肉丝 · 干炒牛河",
     "斜 45°，趁热，凉了就不香了",
     "一盘青椒肉丝，肉丝和青椒丝混在一起，肉丝是酱褐色、青椒翠绿，"
     "表面干爽不泛油光，有几处锅边焦褐。白瓷盘，边缘干净。"
     "画面整体暖、饱和高、明亮通透，像刚出锅的调子。"),
    ("奶白", "preset_rice", "白米饭 · 蒸蛋 · 白切鸡",
     "手机放平，0°，桌面先擦擦",
     "一碗白米饭，饭粒饱满、颗颗分明，表面有轻微的热气，"
     "不是油光也不发亮。白瓷碗，一把木质饭勺搁在碗边。"
     "画面整体中性偏亮、干净，颜色不外溢。"),
    ("清爽", "preset_clear", "白灼虾 · 刺身 · 凉拌",
     "手机放平，0°，背景干净才清爽",
     "一盘白灼虾，七八只弯成弧形摆在白盘里，虾壳是淡粉白、微透，虾尾展开。"
     "旁边一小碟浅色蘸料。白瓷盘。"
     "画面整体偏冷白、明亮通透，有白灼的干净感。"),
    ("冰镇", "preset_icy", "冰淇淋 · 冷饮 · 凉菜",
     "斜 45°，找个亮的地方",
     "两球冰淇淋盛在白瓷碟里，一球奶白、一球浅粉，表面有细微的融化痕迹和光泽，"
     "插一把小木勺。"
     "画面整体偏冷、饱和略高、清爽，像冷饮的调子。"),
    ("原图", "preset_none", "不调",
     "怎么拍都行，不动它",
     "一碗清汤面，面条整齐码在汤里，汤色清浅，撒了几粒葱花，"
     "没有酱色、没有浓油。白瓷碗。"
     "画面保持原样，没有调色痕迹。"),
    ("提亮", "preset_bright", "拍暗了的图",
     "暗着拍，回头拉一把",
     "一碗汤面，在室内光下拍摄，画面明亮通透，汤色和面条都清晰可见，"
     "没有过曝也没有死黑。白瓷碗。"
     "画面整体明亮通透，暗部提起来，但高光没有溢出。"),
]

SPECS = [
    ("建议尺寸", "512 × 512 像素（卡片显示区 86dp，xxxhdpi 下约 344px，512 留余量）"),
    ("画幅比例", "1:1"),
    ("文件格式", "WebP（有损 80%），或 JPG（质量 85）"),
    ("单张体积", "约 60–120 KB，8 张合计控制在 1 MB 以内"),
    ("存放目录", "app/src/main/res/drawable-nodpi/"),
    ("命名规则", "preset_<id>.webp，id 与 FoodPreset 的 id 一一对应"),
]

OUTPUT = (
    "主体完整入画，头尾和边缘不要被裁掉，食物占画面六成以上；"
    "道具成组摆放，不要散落。食物表面保持自然哑光，不要刻意打油光"
    "（汤类可以有自然反光）；光线柔和，不要硬阴影和明显投影。"
    "用途是手机 App 里的方形滤镜缩略图，四角留一点白（卡片是圆角，边角会被切掉）。"
    "画面里不要文字、不要水印、不要边框、不要拼图。"
    "1:1 方图，512×512 或更大。真实手机直出感，轻微噪点，不过度锐化，不做精修。"
)


def full_prompt(body):
    base = body.strip().rstrip("。 ")
    return base + "。" + OUTPUT


def set_cn_style(doc):
    for style_name in ["Normal", "Title", "Heading 1", "Heading 2", "Heading 3"]:
        try:
            style = doc.styles[style_name]
        except KeyError:
            continue
        style.font.name = CN_FONT
        rpr = style.element.get_or_add_rPr()
        rfonts = rpr.find(qn("w:rFonts"))
        if rfonts is None:
            rfonts = rpr.makeelement(qn("w:rFonts"), {})
            rpr.append(rfonts)
        rfonts.set(qn("w:eastAsia"), CN_FONT)


def _repeat_header(row):
    tr_pr = row._tr.get_or_add_trPr()
    tbl_header = OxmlElement("w:tblHeader")
    tbl_header.set(qn("w:val"), "true")
    tr_pr.append(tbl_header)


def build(out_path):
    doc = Document()
    set_cn_style(doc)

    for section in doc.sections:
        section.top_margin = Cm(2.2)
        section.bottom_margin = Cm(2.2)
        section.left_margin = Cm(2.4)
        section.right_margin = Cm(2.4)

    normal = doc.styles["Normal"]
    normal.font.size = Pt(10.5)
    normal.paragraph_format.line_spacing = 1.4

    title = doc.add_heading("食光 · 滤镜图片生成提示词", level=0)
    title.alignment = WD_ALIGN_PARAGRAPH.LEFT

    sub = doc.add_paragraph()
    run = sub.add_run("8 个滤镜，按照片的调子分，不按菜谱")
    run.font.size = Pt(11)
    run.font.color.rgb = RGBColor(0x6B, 0x72, 0x68)

    doc.add_paragraph()

    doc.add_heading("一、怎么用", level=1)
    for text in [
        "每条提示词都是完整的一段，含输出要求，整段复制，别只粘前半句、也别删结尾那几句。",
        "同一批图尽量用同一个工具、同一套关键词，风格才统一；混着生成容易一张冷一张暖。",
        "一次生成 4 张，挑最像手机直出的那张，别挑最精致的——太精致就不像自己拍的了。",
        "生成后按下面的命名规则改好文件名，放进 drawable-nodpi 目录，重新编译就生效，不用改代码。",
        "8 条的结尾段完全一样，想统一改约束就全局替换，不用一条条动。",
    ]:
        doc.add_paragraph(text, style="List Bullet")

    doc.add_heading("二、图片规格", level=1)
    p = doc.add_paragraph(
        "这些要求已经写进每条提示词，下表只是你给文件命名、检查体积时对照用的速查。"
    )
    p.paragraph_format.space_after = Pt(8)

    table = doc.add_table(rows=len(SPECS), cols=2)
    table.style = "Table Grid"
    table.alignment = WD_TABLE_ALIGNMENT.LEFT
    for i, (key, value) in enumerate(SPECS):
        cells = table.rows[i].cells
        cells[0].text = key
        cells[1].text = value
        for cell in cells:
            for para in cell.paragraphs:
                para.paragraph_format.space_before = Pt(2)
                para.paragraph_format.space_after = Pt(2)
                for r in para.runs:
                    r.font.size = Pt(9.5)
        cells[0].paragraphs[0].runs[0].font.bold = True

    doc.add_heading("三、提示词", level=1)

    for index, (label, preset_id, examples, tip, prompt) in enumerate(PRESETS, start=1):
        heading = doc.add_paragraph()
        heading.paragraph_format.space_before = Pt(12)
        heading.paragraph_format.space_after = Pt(2)
        heading.paragraph_format.keep_with_next = True
        r1 = heading.add_run(f"{index:02d}  {label}")
        r1.bold = True
        r1.font.size = Pt(11)
        r2 = heading.add_run(f"    {preset_id}    {examples}")
        r2.font.size = Pt(8.5)
        r2.font.color.rgb = RGBColor(0x8A, 0x93, 0x8B)

        tip_para = doc.add_paragraph()
        tip_para.paragraph_format.space_after = Pt(3)
        tip_para.paragraph_format.left_indent = Cm(0.4)
        tr = tip_para.add_run("拍摄提示：" + tip)
        tr.font.size = Pt(9.5)
        tr.font.color.rgb = RGBColor(0x8A, 0x93, 0x8B)

        body = doc.add_paragraph(full_prompt(prompt))
        body.paragraph_format.space_after = Pt(4)
        body.paragraph_format.left_indent = Cm(0.4)
        for r in body.runs:
            r.font.size = Pt(10)

    doc.add_heading("四、命名对照", level=1)
    nt = doc.add_table(rows=len(PRESETS) + 1, cols=3)
    nt.style = "Table Grid"

    for i, h in enumerate(["滤镜", "文件名", "适合的菜"]):
        cell = nt.rows[0].cells[i]
        cell.text = h
        cell.paragraphs[0].runs[0].font.bold = True
    _repeat_header(nt.rows[0])

    for i, (label, preset_id, examples, tip, _) in enumerate(PRESETS, start=1):
        nt.rows[i].cells[0].text = label
        nt.rows[i].cells[1].text = f"{preset_id}.webp"
        nt.rows[i].cells[2].text = examples

    for row in nt.rows:
        for cell in row.cells:
            for para in cell.paragraphs:
                para.paragraph_format.space_before = Pt(1)
                para.paragraph_format.space_after = Pt(1)
                for run in para.runs:
                    run.font.size = Pt(9)
        tr_pr = row._tr.get_or_add_trPr()
        tr_pr.append(OxmlElement("w:cantSplit"))

    doc.add_heading("五、两点备注", level=1)
    doc.add_paragraph(
        "缺图不会崩。PresetAdapter 会先找 preset_<id>，找不到就退回一块单色，"
        "所以可以分批做，先出几张先看效果。"
    )
    doc.add_paragraph(
        "如果以后要上 release 包并且开了资源压缩，按名字查找可能失效，"
        "那时候改成在 FoodPreset 里显式写 imageRes = R.drawable.preset_xxx。"
    )

    os.makedirs(os.path.dirname(out_path), exist_ok=True)
    doc.save(out_path)
    return out_path


if __name__ == "__main__":
    out = os.path.join("docs", "foodcam-preset-prompts.docx")
    path = build(out)
    print("saved:", os.path.abspath(path))
