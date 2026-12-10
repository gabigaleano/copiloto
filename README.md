# Copiloto

**El clima y la canción que suena, arriba de Google Maps o Waze, en la misma pantalla.**

Copiloto es una app para Android pensada para quienes usan el celular como GPS: en moto, en el auto sin Android Auto ni CarPlay, en bici o en delivery. Elegís a dónde vas, se abre tu navegador de siempre y encima aparece un widget chico con la música y el clima, sin tener que salir del mapa.

<p align="center">
  <img src="docs/inicio.png" width="260" alt="Pantalla principal de Copiloto">
  &nbsp;&nbsp;
  <img src="docs/widget-expandido.png" width="340" alt="Widget expandido con música y clima">
</p>

## Para quién es

- Motociclistas con el celular en el soporte del manubrio.
- Autos sin pantalla con Android Auto o CarPlay (o que no lo quieren usar).
- Repartidores y cualquiera que navega mirando el teléfono y quiere saber, de un vistazo, qué canción suena y si va a llover.

## Qué hace

- **Navegás con la app que ya usás**: Google Maps o Waze. Copiloto no reemplaza al navegador, lo abre.
- **Widget flotante** sobre el mapa con:
  - la canción que suena (cualquier app de música), con play/pausa, siguiente y barra de progreso;
  - el clima actual y, al tocarlo, sensación térmica, viento, mínima/máxima, probabilidad de lluvia y las próximas horas;
  - la **próxima indicación** de Google Maps (giro, distancia y hora de llegada), opcional.
- **Se abre solo** cuando empezás una ruta en Maps (o abrís Waze) y se cierra al terminar. Si lo cerrás, no vuelve hasta el próximo viaje.
- **Búsqueda** "¿A dónde vamos?" con sugerencias mientras escribís.
- **Lugares guardados** (Casa, Trabajo, otros): un toque y arranca la navegación. También se pueden agregar como accesos directos en el inicio del teléfono.
- **Gestos del widget**: arrastrarlo para moverlo, llevarlo a un costado para esconderlo, soltarlo sobre la ✕ de abajo para cerrarlo, mantener la portada 2 s para abrir la app de música y mantener el widget 3 s para abrir Copiloto.
- En **español o inglés** (o el idioma del teléfono).

<p align="center"><img src="docs/widget.png" width="420" alt="Widget compacto"></p>

## Instalación

1. Descargá el último `Copiloto-x.y.apk` desde [Releases](../../releases).
2. Abrilo en el teléfono y permití instalar apps de esa fuente si Android lo pide.
3. Al abrir Copiloto, activá lo que pide la sección **Para empezar**:
   - **Acceso a notificaciones**: para saber cuándo estás navegando y qué canción suena.
   - **Mostrar sobre otras apps**: para dibujar el widget sobre el mapa.
   - **Ubicación aproximada**: solo para el clima de tu zona.

Requiere Android 10 o superior. El selector de idioma aparece en Android 13+.

## Privacidad

- No hay cuentas, publicidad ni analíticas.
- La ubicación aproximada se usa solo para pedir el clima a [Open-Meteo](https://open-meteo.com/).
- Lo que escribís en la búsqueda se envía a [Photon](https://photon.komoot.io/) (OpenStreetMap) para sugerir direcciones.
- Las notificaciones se leen en el teléfono para detectar la navegación y la música; no se guardan ni se envían a ningún lado.

## Compilar

```bash
./gradlew :app:assembleDebug
```

Para un APK firmado de release, creá `keystore.properties` en la raíz (no se sube al repo):

```properties
storeFile=../copiloto-release.jks
storePassword=...
keyAlias=copiloto
keyPassword=...
```

y corré `./gradlew :app:assembleRelease`.

## Contacto

Hecho por **Gabriel Iván Galeano Has**

- GitHub: [@gabigaleano](https://github.com/gabigaleano)
- LinkedIn: [gabigaleanohas](https://www.linkedin.com/in/gabigaleanohas/)

## Licencia

[MIT](LICENSE): podés usar, modificar y compartir el código mencionando al autor.

---

### English

Copiloto is an Android app for people who use their phone as a GPS (motorcycles, cars without Android Auto/CarPlay, bikes, delivery). Pick a destination, it opens Google Maps or Waze, and a small floating widget shows the song that's playing and the weather on top of the map, plus Maps' next turn. It opens by itself when a route starts and closes when it ends. Download the APK from [Releases](../../releases).
