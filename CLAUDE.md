# Règles du projet

## Tests

Les bancs de test émulateurs (téléphone + TV, « Tous les Android », site, stress test, tour des écrans) ont été
supprimés le 28/11/2026 à la demande du propriétaire du projet (jugés trop longs). Ils restent récupérables dans
l'historique git (dernier commit qui les contient : c4f8279).

- Seul workflow de contrôle restant : **Build Android APK** (`.github/workflows/build-android.yml`) : APK signés et
  tests Robolectric. On ne publie que si ce build est vert.
- Captures du site : workflow « Captures du site » (`[screens]` dans le message du commit).
- Ce qui n'est pas couvert par les tests Robolectric doit être vérifié sur la vraie Freebox.
- Rien de propre à Apple (ni appli iPhone/iPad, ni Mac, ni test Safari) : décision du 28/11/2026, Apple trop cher.
