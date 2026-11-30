import { Component, type ErrorInfo, type ReactNode } from 'react';
import './mapUnavailable.css';
import { MAP_UNAVAILABLE_TITLE, mapFailureReason, supportsWebGL2 } from './webgl';

/**
 * The map's own box says why there is no map (30 Nov 2026). It takes the box's place and nothing else: the page's figures,
 * lists and buttons around it keep working. Kept free of maplibre-gl so it is in the main bundle even when the map's own
 * script file cannot be loaded.
 */
export function MapUnavailable({ reason }: { reason: string }) {
  return (
    <div className="ml-unavailable" role="alert" data-testid="map-unavailable">
      <b>{MAP_UNAVAILABLE_TITLE}</b>
      <span>{reason}</span>
    </div>
  );
}

/**
 * Keeps a failure of a map — its lazily loaded script file, or an error while it is set up — inside the map's box, where the
 * screen-wide boundary would otherwise replace the whole page.
 */
export class MapBoundary extends Component<{ children: ReactNode }, { reason: string | null }> {
  state: { reason: string | null } = { reason: null };

  static getDerivedStateFromError(error: unknown) {
    return { reason: mapFailureReason(error, supportsWebGL2()) };
  }

  componentDidCatch(error: unknown, info: ErrorInfo) {
    console.error('map error', error, info.componentStack);
  }

  render() {
    if (this.state.reason === null) return this.props.children;
    return (
      <div className="ml-unavailable-box">
        <MapUnavailable reason={this.state.reason} />
      </div>
    );
  }
}
