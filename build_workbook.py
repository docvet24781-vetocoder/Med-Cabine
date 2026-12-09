from pathlib import Path
import argparse, re, unicodedata
from collections import OrderedDict
from openpyxl import Workbook, load_workbook
from openpyxl.chart import BarChart, Reference
from openpyxl.styles import Font, PatternFill
from openpyxl.worksheet.datavalidation import DataValidation

CAPACITY = 10000
FIRST_DATA_ROW = 8
LAST_DATA_ROW = FIRST_DATA_ROW + CAPACITY - 1

def clean_name(value):
    if value is None or isinstance(value, (int, float)): return ''
    return re.sub(r'\s+', ' ', unicodedata.normalize('NFKC', str(value)).strip())

def key_name(value): return clean_name(value).casefold()

def extract_source(path):
    wb = load_workbook(path, data_only=True, read_only=True)
    if 'Liste' not in wb.sheetnames: raise ValueError("La feuille source 'Liste' est introuvable.")
    ws = wb['Liste']; records=[]; products=OrderedDict(); previous={}
    for row in range(5, ws.max_row+1):
        name=clean_name(ws.cell(row,2).value); raw=ws.cell(row,3).value
        amount=raw if isinstance(raw,(int,float)) and not isinstance(raw,bool) else None
        if not name and amount is None: continue
        lower=name.casefold()
        typ='Versement' if 'versement' in lower else ('Achat' if lower=='achat' else 'Autre dépense')
        product='' if lower=='achat' or 'versement' in lower or lower.startswith('reste') else name
        carry=previous.get(key_name(product)) if product and amount is None else None
        records.append({'source_row':row,'type':typ,'name':product,'label':name if not product else '',
                        'amount':amount,'carry_price':carry[0] if carry else None,'carry_from':carry[1] if carry else None})
        if product and amount is not None: previous[key_name(product)]=(amount,row)
        if product:
            p=products.setdefault(key_name(product),{'name':product,'last':None,'count':0,'prices':[]})
            p['count']+=1
            if amount is not None: p['last']=amount; p['prices'].append(amount)
    wb.close()
    return records,list(products.values())

def build(path, records, products, with_data):
    wb=Workbook(); ws=wb.active; ws.title='Opérations'
    cat=wb.create_sheet('Catalogue'); search=wb.create_sheet('Recherche')
    dash=wb.create_sheet('Tableau de bord'); guide=wb.create_sheet("Mode d'emploi")
    labels=['N°','Date','Type opération','Code produit','Produit / Libellé','Quantité','Prix saisi (DA)','Prix retenu (DA)','Montant (DA)','Écart prix (DA)','Variation (%)','Notes']
    ws['A1']='MED-CABINE | SUIVI DES ACHATS'; ws['A2']='Registre intelligent — 10 000 opérations — DZD'
    for col,label in enumerate(labels,1):
        c=ws.cell(7,col,label); c.font=Font(bold=True,color='FFFFFF'); c.fill=PatternFill('solid',fgColor='168C86')
    ws.freeze_panes='E8'
    dv=DataValidation(type='list',formula1='"Achat,Versement,Vente,Autre dépense"',allow_blank=True); ws.add_data_validation(dv); dv.add('C8:C10007')
    for r in range(8,10008):
        ws.cell(r,1,f'=IF(COUNTA(B{r}:C{r},E{r}:G{r},L{r})=0,"",ROW()-7)')
        ws.cell(r,4,f'=IF(E{r}="","",IFERROR(INDEX(Catalogue!$A$8:$A$2007,MATCH(E{r},Catalogue!$B$8:$B$2007,0)),""))')
        ws.cell(r,8,f'=IF(G{r}<>"",G{r},IF(E{r}="","",IFERROR(INDEX(Catalogue!$D$8:$D$2007,MATCH(E{r},Catalogue!$B$8:$B$2007,0)),"")))')
        ws.cell(r,9,f'=IF(AND(E{r}="",G{r}<>""),G{r},IF(H{r}="","",IF(F{r}="",H{r},F{r}*H{r})))')
    if with_data:
        for r,rec in enumerate(records,8):
            ws.cell(r,3,rec['type']); ws.cell(r,5,rec['name'])
            ws.cell(r,7,rec['amount'] if rec['amount'] is not None else rec['carry_price'])
            if rec['label']: ws.cell(r,12,'Libellé source : '+rec['label'])
            elif rec['carry_price'] is not None: ws.cell(r,12,f"Prix repris de la ligne source {rec['carry_from']}.")
    for col,width in enumerate([8,14,19,15,34,12,17,17,18,16,15,34],1): ws.column_dimensions[chr(64+col)].width=width
    cat_headers=['Code produit','Nom produit','Occurrences','Dernier prix connu (DA)','Prix max (DA)','Prix min (DA)','Prix moyen (DA)','Notes']
    for col,label in enumerate(cat_headers,1): cat.cell(7,col,label)
    for r,p in enumerate(products,8):
        cat.cell(r,1,f'PRD-{r-7:05d}'); cat.cell(r,2,p['name']); cat.cell(r,3,f'=COUNTIF(\'Opérations\'!E8:E10007,B{r})')
        cat.cell(r,4,f'=IFERROR(LOOKUP(2,1/(\'Opérations\'!E8:E10007=B{r})/(\'Opérations\'!G8:G10007<>""),\'Opérations\'!G8:G10007),"")')
    search['A4']='ابحث عن منتج'; search['A7']='=IFERROR(FILTER(Catalogue!A8:C2007,ISNUMBER(SEARCH(B4,Catalogue!B8:B2007))),"Aucun résultat")'
    dash['A4']='Total des achats'; dash['B4']='=SUM(\'Opérations\'!I8:I10007)'
    dash['A27']='Type'; dash['B27']='Montant (DA)'
    for r,t in enumerate(['Achat','Versement','Vente','Autre dépense'],28):
        dash.cell(r,1,t); dash.cell(r,2,f'=SUMIF(\'Opérations\'!C8:C10007,A{r},\'Opérations\'!I8:I10007)')
    chart=BarChart(); chart.add_data(Reference(dash,min_col=2,min_row=27,max_row=31),titles_from_data=True); chart.set_categories(Reference(dash,min_col=1,min_row=28,max_row=31)); dash.add_chart(chart,'D26')
    guide['A1']="Guide d'utilisation — classeur sans macros"
    Path(path).parent.mkdir(parents=True,exist_ok=True); wb.save(path)

def main():
    ap=argparse.ArgumentParser(); ap.add_argument('--source',required=True); ap.add_argument('--out-dir',default='dist'); args=ap.parse_args()
    records,products=extract_source(args.source); out=Path(args.out_dir)
    build(out/'Feuille_Achats_Vide.xlsx',[],[],False); build(out/'Feuille_Achats_Donnees.xlsx',records,products,True)
    print(f'records={len(records)} products={len(products)}')

if __name__=='__main__': main()
