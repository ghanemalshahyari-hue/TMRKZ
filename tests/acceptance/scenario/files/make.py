"""Invented files for the file reading trial (ADR-147): empty desert points, made-up site names. Run: python make.py, then node pdf.mjs"""
import os
from docx import Document
from openpyxl import Workbook
from pptx import Presentation
from pptx.util import Inches
H = os.path.dirname(os.path.abspath(__file__))
P = lambda n: os.path.join(H, n)
# Word: prose, a table in degrees and minutes, and the main site said only in words
d = Document()
d.add_heading('مذكرة: مواقع التمركز المبدئية', 0)
d.add_paragraph('يتخذ معسكر الواحة مقراً رئيسياً، وإحداثيه 23°45\'10"N 54°20\'30"E، وتتمركز فيه القيادة الرئيسية أ. وتتبع له المواقع الواردة في الجدول أدناه.')
d.add_paragraph('عُقد الاجتماع في 12/03/2026 بحضور 14 شخصاً، وبلغت التكلفة 24.50 مليون درهم.')
t = d.add_table(rows=1, cols=4)
for c, v in zip(t.rows[0].cells, ['م', 'الموقع', 'الوحدة', 'الإحداثي']): c.text = v
for r in [('1', 'موقع السدر', 'شعبة أ5', "23°47.500'N 54°24.250'E"), ('2', 'موقع الغاف', 'وحدة غير موجودة', "23°41.200'N 54°18.900'E"), ('3', 'موقع الأثل', 'شعبه ا5', '٢٣٫٧٢١٠ ، ٥٤٫٤١٥٠')]:
    for c, v in zip(t.add_row().cells, r): c.text = v
d.save(P('memo.docx'))
# Excel: longitude before latitude under headings, one row exchanged, one without a position
w = Workbook(); s = w.active; s.title = 'المواقع'
s.append(['اسم الموقع', 'خط الطول', 'خط العرض', 'ملاحظات'])
for r in [('نقطة الرمال 1', 54.9012, 23.3051, 'سور'), ('نقطة الرمال 2', 54.9533, 23.3322, ''), ('نقطة الرمال 3', 23.3601, 54.9871, ''), ('نقطة الرمال 4', None, None, 'الإحداثي لاحقاً')]: s.append(r)
s2 = w.create_sheet('حدود الساحة')
s2.append(['النقطة', 'Easting', 'Northing', 'النطاق'])
for r in [('أ', 262000, 2600000, '40R'), ('ب', 264000, 2600000, '40R'), ('ج', 264000, 2598500, '40R'), ('د', 262000, 2598500, '40R')]: s2.append(r)
w.save(P('table.xlsx'))
# PowerPoint: loose text boxes, a military grid reference
p = Presentation(); sl = p.slides.add_slide(p.slide_layouts[6])
for x, y, v in [(5, .6, 'خطة الانتشار للتدريب'), (5, 2, 'المنطقة الرئيسية لشعبة أ5\n40Q BM 62000 00000'), (1, 2, 'المنطقة الفرعية لشعبة أ5\n40R BM 68000 04000')]:
    sl.shapes.add_textbox(Inches(x), Inches(y), Inches(4), Inches(1.2)).text_frame.text = v
p.save(P('slides.pptx'))
open(P('random.txt'), 'w', encoding='utf8').write('السلام عليكم، أرسل لكم النقاط على عجل\nالبئر القديم N 23 15 20 E 55 10 05 والثاني بعده عند 23.2650,55.2010 واسمه بئر الطلح\nرقم الهاتف 0500000000 والموعد 24/11\n')
