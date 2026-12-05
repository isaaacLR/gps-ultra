# GPS Ultra – Advanced GPS Emulator para Android

Simulador de ubicación con mapa interactivo, movimiento realista, rutas dibujadas a mano y ubicaciones favoritas.
Usa el mecanismo oficial de Android (app de ubicación simulada en *Opciones de desarrollador*) y **no** oculta que la ubicación es simulada.

## Descargar el APK

El APK firmado (Release) se compila automáticamente con GitHub Actions en cada cambio y se publica en
**Releases → Latest → Assets → `GPS-Ultra-v1.0.N.apk`**.

## Instalar

1. Abre la página de *Releases* desde el teléfono y descarga el `.apk`.
2. Ábrelo. Si Android lo pide, permite *Instalar apps desconocidas* para el navegador o el gestor de archivos.
3. Abre **GPS Ultra** y concede el permiso de ubicación (y notificaciones).

## Activar la ubicación simulada (una sola vez)

1. **Ajustes › Acerca del teléfono** (en Samsung: *Información de software*) → toca 7 veces **Número de compilación**.
2. **Ajustes › Sistema › Opciones de desarrollador** → **Seleccionar app de ubicación simulada** → **GPS Ultra**.
3. Vuelve a la app y pulsa **Iniciar**. (La app te guía con un botón que abre esa pantalla.)

## Funciones

- **Ubicación simulada en cualquier lugar**: búsqueda por nombre/dirección/ciudad/país, toque en el mapa, coordenadas manuales (también pegando `lat, lon` en la búsqueda). Se mantiene activa en segundo plano con un servicio en primer plano y notificación (pausar / reanudar / detener).
- **Movimiento realista** (motor propio): aceleración y frenado progresivos, frenado antes de curvas y paradas, variación suave de velocidad, pausas, rumbo y velocidad reportados en cada posición, y ruido GPS sutil opcional.
  - **Estático** · **Aleatorio** dentro de un radio (curvas suaves sin saltos, pausas configurables) · **Ruta personalizada** · **Circular** · **Punto a punto**.
  - Rutas: tocar para añadir puntos, tocar cerca de la línea para insertar intermedios, **dibujar con el dedo**, arrastrar puntos en el mapa, reordenar arrastrando en la lista, pausas por punto, invertir, deshacer, *solo ida*, *ida y vuelta* o *circuito*, repetir indefinidamente. Velocidades predefinidas (caminar, correr, bici, auto) o 1–150 km/h. Recorrido y trayecto realizado visibles en el mapa.
- **Tipos de mapa**: Oscuro (por defecto), Normal, Satélite, Terreno, Híbrido y OpenStreetMap, sin perder la ubicación, ruta ni configuración.
- **Favoritos**: guardar con nombre, coordenadas y dirección; editar, eliminar, reordenar, ordenar (nombre, recientes, cercanía); accesos rápidos bajo la barra de búsqueda; *Simular* con un toque (mantén presionado un acceso rápido).
- Toda la configuración se conserva entre sesiones.

## Limitaciones de Android

- Las apps pueden detectar que una ubicación es simulada (Android la marca así) y algunas la rechazan; la app lo explica en *Configuración y compatibilidad* y avisa si Google Play Services no acepta el modo simulado.
- Algunos fabricantes detienen apps en segundo plano: quita las restricciones de batería de GPS Ultra si la simulación se detiene con la pantalla apagada.

## Compilar (opcional)

`./gradlew assembleRelease` (JDK 17, Android SDK 35). El keystore de firma está en `keystore/`; para un repositorio público, muévelo a *secrets* (`GPSULTRA_KEYSTORE`, `GPSULTRA_STORE_PASSWORD`, `GPSULTRA_KEY_ALIAS`, `GPSULTRA_KEY_PASSWORD`).

Mapas: © Esri (Normal, Satélite, Terreno, Híbrido) y © OpenStreetMap contributors. Búsqueda: Nominatim.
