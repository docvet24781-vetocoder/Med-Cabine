import tempfile, unittest
from pathlib import Path
from openpyxl import Workbook, load_workbook
from build_workbook import extract_source, build, FIRST_DATA_ROW, LAST_DATA_ROW

class WorkbookBuilderTests(unittest.TestCase):
    def fixture(self, path):
        wb=Workbook(); ws=wb.active; ws.title='Liste'
        ws['B4']='Article'; ws['C4']='Coût'
        ws['B5']='Produit A'; ws['C5']=120
        ws['B6']='Produit A'
        ws['B7']='versement'; ws['C7']=-50
        ws['C8']=75
        ws['B9']='Produit B'
        wb.save(path)

    def test_extract_and_carry_forward_only_from_prior_price(self):
        with tempfile.TemporaryDirectory() as td:
            src=Path(td)/'source.xlsx'; self.fixture(src)
            records, products=extract_source(src)
            self.assertEqual(len(records),5)
            self.assertEqual(records[1]['carry_price'],120)
            self.assertEqual(records[1]['carry_from'],5)
            self.assertIsNone(records[4]['carry_price'])
            self.assertEqual(records[2]['type'],'Versement')
            self.assertEqual(records[2]['name'],'')
            self.assertEqual(records[3]['name'],'')
            self.assertEqual(len(products),2)

    def test_templates_and_populated_output(self):
        with tempfile.TemporaryDirectory() as td:
            src=Path(td)/'source.xlsx'; self.fixture(src)
            records, products=extract_source(src)
            empty=Path(td)/'empty.xlsx'; filled=Path(td)/'filled.xlsx'
            build(empty,[],[],False); build(filled,records,products,True)
            for path in (empty,filled):
                wb=load_workbook(path,data_only=False)
                self.assertEqual(wb.sheetnames,['Opérations','Catalogue','Recherche','Tableau de bord',"Mode d'emploi"])
                self.assertEqual(wb['Opérations'].max_row,LAST_DATA_ROW)
                self.assertIsNotNone(wb['Opérations']['I8'].value)
                self.assertTrue(wb['Tableau de bord']._charts)
            wb=load_workbook(filled,data_only=False)
            ws=wb['Opérations']
            self.assertEqual(ws['G9'].value,120)
            self.assertEqual(ws['G10'].value,-50)
            self.assertEqual(ws['G11'].value,75)
            self.assertEqual(ws['E10'].value,None)

if __name__=='__main__': unittest.main()
