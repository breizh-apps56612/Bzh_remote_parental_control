# Règles du projet

## Tests

Les bancs de test émulateurs (téléphone + TV, « Tous les Android », site, stress test, tour des écrans) ont été
supprimés le 28/11/2026 à la demande du propriétaire du projet (jugés trop longs). Ils restent récupérables dans
l'historique git (dernier commit qui les contient : c4f8279).

- Seul workflow de contrôle restant : **Build Android APK** (`.github/workflows/build-android.yml`) : APK signés et
  tests du code commun (JUnit, `shared`). On ne publie que si ce build est vert.
- Robolectric supprimé le 28/11/2026 (tests des écrans téléphone et TV, captures du site) : récupérable au commit b4f8a61.
- Les écrans et tout ce qui touche la box doit être vérifié sur la vraie Freebox.
- Rien de propre à Apple (ni appli iPhone/iPad, ni Mac, ni test Safari) : décision du 28/11/2026, Apple trop cher.
