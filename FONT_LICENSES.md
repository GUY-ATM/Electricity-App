# 内置字体授权说明

本项目歌词屏显支持 8 种字体：1 种用系统字体，7 种随 APK 分发。随包分发的全部是
**SIL Open Font License 1.1（OFL-1.1）**，可以自由使用、修改、再分发（含商业用途），
只需保留版权声明与许可证原文。

| 屏上名称 | 实际字体 | 授权 | 文件 | 体积 |
|---|---|---|---|---|
| 黑体（默认） | Android 系统字体（`Typeface.DEFAULT` + 合成粗体） | 随系统，不涉及分发 | 不打包 | — |
| 楷体（霞鹜） | 霞鹜文楷 LXGW WenKai v1.530 | OFL-1.1 | `lyric_kai.ttf` | 3.4 MB |
| 宋体（思源） | 思源宋体 Noto Serif SC（固定 `wght=400`） | OFL-1.1 | `lyric_song.ttf` | 3.0 MB |
| 书法楷（马善政） | Ma Shan Zheng | OFL-1.1 | `lyric_mashan.ttf` | 2.9 MB |
| 小薇（细手写） | ZCOOL XiaoWei | OFL-1.1 | `lyric_xiaowei.ttf` | 1.9 MB |
| 快乐体（圆胖） | ZCOOL KuaiLe | OFL-1.1 | `lyric_kuaile.ttf` | 0.7 MB |
| 得意黑（斜黑） | Smiley Sans Oblique | OFL-1.1 | `lyric_smiley.ttf` | 0.9 MB |
| 黄油体（粗圆） | ZCOOL QingKe HuangYou | OFL-1.1 | `lyric_huangyou.ttf` | 1.9 MB |

许可证原文随包附带（`app/src/main/assets/fonts/LICENSE-*.txt`），也随源码仓库分发。

## 上游来源

- 霞鹜文楷 <https://github.com/lxgw/LxgwWenKai>（`v1.530` 的 `LXGWWenKai-Regular.ttf`，版权归 LXGW）
- 思源宋体 <https://github.com/google/fonts/tree/main/ofl/notoserifsc>（`NotoSerifSC[wght].ttf`，Copyright 2012 Google Inc.）
- 马善政楷书 <https://github.com/googlefonts/mashanzheng>（Copyright 2018 The MaShanZheng Project Authors）
- 得意黑 <https://github.com/atelier-anchor/smiley-sans>（Copyright 2022 The Smiley Sans Project Authors）
- 站酷小薇 / 快乐体 / 黄油体 <https://github.com/googlefonts>（各 ZCOOL Project Authors）

后五款都来自 Google Fonts 的 `ofl/` 目录，仓库里有同一份 OFL 原文。

## 做了哪些修改

只做了**子集化**（裁剪字符集），没有改动任何字形轮廓。

### 两档字符集

| 档位 | 字符 | 用在 |
|---|---|---|
| 7 551 字 | GB2312 全部码位 + ASCII + 常用标点 + 圈码 ①~⑩ | 楷体、宋体（先做的，保守） |
| **3 868 字** | 3500 常用汉字 + ASCII + 常用标点 | 后五款候选 |

3 868 字这档是刻意压体积：马善政楷书原始 5.5 MB，GB2312 全量子集后 5.5 MB（几乎没省，
因为笔画复杂、点数据大），换成 3 868 字后 **2.9 MB（省 47%）**。代价是 GB2312 二级汉字
里的生僻字会回退系统黑体 —— 古风歌词偶尔会碰到，实机上表现为"某一个字变成黑体"。

参数：

```bash
--no-hinting --layout-features='' \
--drop-tables+=DSIG,hdmx,VDMX,LTSH,gasp,meta \
--name-IDs='*' --name-legacy --name-languages='*'
```

`--name-IDs='*'` 不能省：pyftsubset 默认会裁掉 name ID 13/14（OFL 许可声明），
那等于删掉了授权信息，违反 OFL。

思源宋体额外一步：用 `fontTools.varLib.instancer` 把可变字体固定为 `wght=400`，
因为该文件的默认 instance 是 **ExtraLight(200)**，不固定就会渲染成极细字重。

## 复现子集化

```bash
# 1) 3868 字字符集
python - <<'PY'
chars = set(open('3500.txt', encoding='utf-8').read())   # 3500 常用汉字
chars |= set(chr(c) for c in range(0x20, 0x7F))          # ASCII
chars |= set('　、。〃々〈〉《》「」『』【】〔〕〖〗…“”‘’•–—～￥·①②③')
open('chars_3500.txt','w',encoding='utf-8').write(''.join(sorted(chars)))
PY

# 2) 逐款子集
for f in mashanzheng SmileySans-Oblique zcool_kuaile zcool_xiaowei zcool_huangyou; do
  pyftsubset "$f.ttf" --text-file=chars_3500.txt --output-file="out/$f.ttf" \
    --no-hinting --layout-features='' \
    --drop-tables+=DSIG,hdmx,VDMX,LTSH,gasp,meta \
    --name-IDs='*' --name-legacy --name-languages='*'
done
```

### 字形溢出测量（决定 `LyricFont.padLeft/padBottom`）

书法类字体的笔画会越出 em 框，位图按 `fontMetrics` 裁就会切掉竖钩和捺脚。
`LyricFont` 里那三个 `pad*` 字段的数值是这么测出来的：

```python
from fontTools.ttLib import TTFont
chars = set(open('chars_3500.txt', encoding='utf-8').read())
t = TTFont('out/lyric_mashan.ttf'); hh = t['hhea']; upm = t['head'].unitsPerEm
cmap = t.getBestCmap(); ot = ob = ol = 0
for ch in chars:
    g = t['glyf'].get(cmap.get(ord(ch)))
    if g is None or g.numberOfContours == 0: continue
    ot = max(ot, g.yMax - hh.ascent)          # 向上溢出
    ob = max(ob, hh.descent - g.yMin)         # 向下溢出（负数 descent，越负越下）
    ol = max(ol, -g.xMin)                     # 向左溢出
k = 28 / upm                                   # 屏上字号 28px
print('top %.1f bottom %.1f left %.1f (px)' % (ot*k, ob*k, ol*k))
```

实测（28 px）：马善政 `top 0 / bottom 7.1 / left 6.7` —— 所以 `padBottom=8, padLeft=7`；
小薇 bottom 2.5 → 3；得意黑 left 3.3 → 4、bottom 1.4 → 2；快乐体 left 1.5 → 2；
黄油体 1.0 以内，取 1。**换字体或改字号必须重测**，否则要么裁字要么白传黑边。

## OFL 的两个注意点

1. **霞鹜文楷带保留字体名**（'霞鹜'、'LXGW'）。它的 ADDITIONAL PERMISSION 明确
   允许**子集化**后继续使用原名，所以本仓库的子集文件没有改名。
   若将来修改了字形（而非仅裁剪字符集），必须改用别的字体名。其余六款无保留名。
2. 提供给第三方时，**必须附带 OFL 原文与版权声明**。本仓库同时放进 `assets/fonts/`
   （随 APK 分发）和仓库目录（随源码分发），两边都不缺。
