<template>
  <button id="fullscreen" type="button" class="mr-16 flex cursor-pointer bg-transparent" :aria-label="t(isFullscreen ? '退出全屏' : '进入全屏')" @click="toggle">
    <i :class="isFullscreen ? 'i-fe:minimize' : 'i-fe:maximize'" aria-hidden="true" />
  </button>
</template>

<script setup>
import { useFullscreen } from '@vueuse/core'
import { t } from '@/i18n'

const { isFullscreen, toggle } = useFullscreen()
</script>
