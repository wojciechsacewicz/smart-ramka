import worker from '../../worker/index';
import { DEVICE_ORIGIN } from '../../worker/device-auth';

export default {
  fetch(request: Request, env: Parameters<typeof worker.fetch>[1]) {
    const incoming = new URL(request.url);
    return worker.fetch(new Request(DEVICE_ORIGIN + incoming.pathname + incoming.search, request), env);
  },
};
