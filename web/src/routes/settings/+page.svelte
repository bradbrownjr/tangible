<script lang="ts">
    import { goto } from '$app/navigation';
    import { onMount } from 'svelte';

    onMount(() => goto('/settings/appearance', { replace: true }));
</script>
