# Med-Cabine — Suivi des achats

Projet autonome de génération de classeurs Excel pour le suivi des achats et opérations quotidiennes. Le classeur prévoit 10 000 lignes d'opérations et fonctionne sans macros VBA.

## Génération locale

```bash
python -m pip install -r requirements.txt
python build_workbook.py --source /chemin/prive/HMiDAT.xlsx --out-dir dist
```

Le script lit uniquement les colonnes B et C de la feuille `Liste`, à partir de la ligne 5. Le fichier source reste local et n'est jamais copié dans le dépôt. Deux classeurs sont générés : un modèle vide et une version avec les montants importés.

## Règles de confidentialité

Le dépôt GitHub est public. Ne jamais y ajouter le fichier source, les classeurs contenant des achats réels ou des données personnelles. Les extensions Excel sont exclues par `.gitignore`.

## Tests

```bash
python -m unittest -v
```

GitHub Actions lance les tests à chaque push et pull request.
