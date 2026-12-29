import { redirect } from '@sveltejs/kit';
import type { PageLoad } from './$types';

// Opened as a dialog on the collection page. Old links land there instead.
export const load: PageLoad = ({ params }) => {
    redirect(302, `/collections/${params.id}`);
};
