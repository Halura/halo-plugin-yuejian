<script setup lang="ts">
import { ref } from "vue";

const stage = ref("T01 骨架");
</script>

<template>
  <div class="yuejian-console">
    <h1>阅间</h1>
    <p>当前阶段：{{ stage }}</p>
    <p>尚未实现设置、绑定与同步功能。</p>
  </div>
</template>
